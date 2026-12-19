package studio.fx.player.bukkit;

import org.bukkit.NamespacedKey;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;
import studio.fx.player.format.Playback;
import studio.fx.player.runtime.Anchor;
import studio.fx.player.runtime.AnchorPose;
import studio.fx.player.runtime.EffectInstance;
import studio.fx.player.runtime.EndReason;
import studio.fx.player.runtime.FxBackend;
import studio.fx.player.runtime.InstanceManager;
import studio.fx.player.runtime.PlayOptions;

import java.util.LinkedHashSet;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.logging.Logger;

/** Main-thread player driven by the host plugin. Only removes handles owned by its instances. */
public final class EmbeddedFx implements AutoCloseable {
    private static final PlayOptions HOLD = PlayOptions.DEFAULT.withUntilStopped(true);
    private final Server server;
    private final InstanceManager manager;
    private final Function<UUID, Anchor> anchors;
    private final LongSupplier clock;
    private final int maxDisplays;
    private final LinkedHashSet<String> pendingDetach = new LinkedHashSet<>();
    private final LinkedHashSet<UUID> pendingStop = new LinkedHashSet<>();
    private int reserved;
    private long skipped;
    private long currentTick;
    private boolean busy;
    private boolean closed;

    public EmbeddedFx(Plugin plugin, int maxInstances, int maxPerAnchor, int maxDisplays) {
        this(plugin.getServer(), new BukkitBackend(new NamespacedKey(plugin, "fx_instance"), 2), plugin.getLogger(),
                plugin.getServer()::getCurrentTick, id -> {
                    var entity = plugin.getServer().getEntity(id);
                    return entity == null ? null : new EntityAnchor(entity);
                }, maxInstances, maxPerAnchor, maxDisplays);
    }

    EmbeddedFx(FxBackend backend, Logger logger, LongSupplier clock, Function<UUID, Anchor> anchors,
               int maxInstances, int maxPerAnchor, int maxDisplays) {
        this(null, backend, logger, clock, anchors, maxInstances, maxPerAnchor, maxDisplays);
    }

    EmbeddedFx(Server server, FxBackend backend, Logger logger, LongSupplier clock, Function<UUID, Anchor> anchors,
               int maxInstances, int maxPerAnchor, int maxDisplays) {
        this.server = server;
        if (maxInstances < 1 || maxPerAnchor < 1 || maxDisplays < 0)
            throw new IllegalArgumentException("Invalid effect budget");
        this.anchors = anchors;
        this.clock = clock;
        this.maxDisplays = maxDisplays;
        manager = new InstanceManager(backend, logger, maxInstances, maxPerAnchor,
                () -> currentTick, instance -> reserved -= instance.playback().entities().size());
    }

    public int size() { return manager.size(); }
    public int reservedDisplays() { return reserved; }
    public long skipped() { return skipped; }

    /** A rejected visual never blocks skill execution. Tick zero is played synchronously. */
    public boolean play(Playback playback, UUID anchor) {
        return start(playback, anchor, false) != null;
    }

    /** Return the accepted instance ID, even for immediate completion. Hold keeps the final state until stop or timeout. */
    public UUID start(Playback playback, UUID anchor, boolean hold) {
        return start(playback, anchor, hold, null);
    }

    /** Follow a moving display even when a file defaults to a fixed anchor.
     * Charge the original owner, not the transient entity, for per-caster budgets and cleanup. */
    public UUID startFollowing(Playback playback, UUID owner, UUID display) {
        if (display == null) return skip();
        return start(playback, owner, true, () -> anchors.apply(display));
    }

    /** Play at a fixed point, retaining the owner's lifetime, detach key and budgets. */
    public UUID startAt(Playback playback, UUID owner, UUID world, double x, double y, double z,
                        float yaw, boolean hold) {
        if (server == null) return skip();
        if (!server.isPrimaryThread()) throw new IllegalStateException("FX playback requires the primary server thread");
        if (world == null || !Double.isFinite(x) || !Double.isFinite(y)
                || !Double.isFinite(z) || !Float.isFinite(yaw)) return skip();
        return start(playback, owner, hold, () -> {
            World level = server.getWorld(world);
            if (level == null) return null;
            var entity = server.getEntity(owner);
            if (entity == null) return null;
            return new PointAnchor(server, entity, level, new AnchorPose(level.getName(), x, y, z, yaw));
        });
    }

    private record PointAnchor(Server server, Entity owner, World world, AnchorPose point) implements Anchor {
        @Override public boolean moves() { return false; }
        @Override public String key() { return owner.getUniqueId().toString(); }
        @Override public AnchorPose pose() {
            if (!owner.isValid() || owner.isDead() || owner.getWorld() != world
                    || server.getWorld(world.getUID()) != world) return null;
            int cx = (int) Math.floor(point.x()) >> 4;
            int cz = (int) Math.floor(point.z()) >> 4;
            return world.isChunkLoaded(cx, cz) ? point : null;
        }
    }

    private UUID start(Playback playback, UUID anchor, boolean hold, Supplier<Anchor> point) {
        if (closed || busy || anchor == null || playback == null) return skip();
        int count = playback.entities().size();
        if (count > maxDisplays - reserved) return skip();
        busy = true;
        reserved += count;
        EffectInstance instance = null;
        try {
            currentTick = clock.getAsLong();
            Anchor source = point == null ? anchors.apply(anchor) : point.get();
            if (source == null) return skip();
            var bound = new BoundAnchor(anchor.toString(), source, point == null && playback.anchorFixed());
            instance = manager.play(playback, bound, hold ? HOLD : PlayOptions.DEFAULT);
            bound.instanceId = instance.id();
        } catch (InstanceManager.LimitException | RuntimeException failure) {
            return skip();
        } finally {
            // Once registered, the end callback owns the reservation, even for tick-zero failures.
            if (instance == null) reserved -= count;
            finish();
        }
        if (instance.running() || instance.endReason() == EndReason.COMPLETED) return instance.id();
        return skip();
    }

    private UUID skip() {
        skipped++;
        return null;
    }

    public boolean active(UUID id) {
        if (closed || id == null || pendingStop.contains(id)) return false;
        var instance = manager.get(id);
        return instance != null && instance.running() && !pendingDetach.contains(instance.anchor().key());
    }

    /** Request one stop. During playback callbacks, removal waits until all new handles are recorded. */
    public boolean stop(UUID id) {
        if (!active(id)) return false;
        pendingStop.add(id);
        if (!busy) finish();
        return true;
    }

    public void tick() {
        if (closed || busy || manager.size() == 0) return;
        busy = true;
        try {
            currentTick = clock.getAsLong();
            manager.tickAll();
        } finally {
            finish();
        }
    }

    public void detach(UUID anchor) {
        if (closed) return;
        pendingDetach.add(anchor.toString());
        if (!busy) finish();
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        if (!busy) finish();
    }

    // A spawn event may synchronously unload the plugin before EffectInstance records its handle.
    // Stop only after the current manager call has returned, including callbacks from remove().
    private void finish() {
        busy = true;
        try {
            while (!closed && (!pendingStop.isEmpty() || !pendingDetach.isEmpty())) {
                if (!pendingStop.isEmpty()) {
                    manager.stop(pendingStop.removeFirst(), EndReason.STOPPED);
                } else {
                    // Keep the key marked while remove callbacks inspect the other instances.
                    manager.stopByKey(pendingDetach.getFirst(), EndReason.CASTER_GONE);
                    pendingDetach.removeFirst();
                }
            }
            if (closed) {
                pendingStop.clear();
                pendingDetach.clear();
                manager.stopAll(EndReason.PLUGIN_DISABLE);
            }
        } finally {
            busy = false;
        }
    }

    private final class BoundAnchor implements Anchor {
        private final String key;
        private final Anchor source;
        private final boolean fixed;
        private AnchorPose origin;
        private UUID instanceId;

        BoundAnchor(String key, Anchor source, boolean fixed) {
            this.key = key;
            this.source = source;
            this.fixed = fixed;
        }

        @Override public String key() { return key; }
        @Override public boolean moves() { return !fixed && source.moves(); }
        @Override public AnchorPose pose() {
            // A peer may have requested this stop earlier in the same tickAll snapshot.
            if (closed || pendingDetach.contains(key) || pendingStop.contains(instanceId)) return null;
            var current = source.pose();
            if (!fixed || current == null) return current;
            // Freeze the transform, not the owner's lifetime. EffectInstance detects world changes.
            if (origin == null) origin = current;
            return origin.world().equals(current.world()) ? origin : current;
        }
        @Override public EndReason goneReason() {
            return pendingStop.contains(instanceId) ? EndReason.STOPPED : EndReason.CASTER_GONE;
        }
    }
}
