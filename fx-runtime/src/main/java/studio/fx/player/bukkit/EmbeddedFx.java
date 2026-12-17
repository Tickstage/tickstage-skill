package studio.fx.player.bukkit;

import org.bukkit.NamespacedKey;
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
import java.util.logging.Logger;

/** Main-thread player driven by the host plugin. Only removes handles owned by its instances. */
public final class EmbeddedFx implements AutoCloseable {
    private final InstanceManager manager;
    private final Function<UUID, Anchor> anchors;
    private final LongSupplier clock;
    private final int maxDisplays;
    private final LinkedHashSet<String> pendingDetach = new LinkedHashSet<>();
    private int reserved;
    private long skipped;
    private long currentTick;
    private boolean busy;
    private boolean closed;

    public EmbeddedFx(Plugin plugin, int maxInstances, int maxPerAnchor, int maxDisplays) {
        this(new BukkitBackend(new NamespacedKey(plugin, "fx_instance"), 2), plugin.getLogger(),
                plugin.getServer()::getCurrentTick, id -> {
                    var entity = plugin.getServer().getEntity(id);
                    return entity == null ? null : new EntityAnchor(entity);
                }, maxInstances, maxPerAnchor, maxDisplays);
    }

    EmbeddedFx(FxBackend backend, Logger logger, LongSupplier clock, Function<UUID, Anchor> anchors,
               int maxInstances, int maxPerAnchor, int maxDisplays) {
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
        if (closed || busy || anchor == null || playback == null) return skip();
        int count = playback.entities().size();
        if (count > maxDisplays - reserved) return skip();
        busy = true;
        reserved += count;
        EffectInstance instance = null;
        try {
            currentTick = clock.getAsLong();
            Anchor source = anchors.apply(anchor);
            if (source == null) return skip();
            if (playback.anchorFixed()) source = Anchor.fixed(source.pose());
            instance = manager.play(playback, new BoundAnchor(anchor.toString(), source), PlayOptions.DEFAULT);
        } catch (InstanceManager.LimitException | RuntimeException failure) {
            return skip();
        } finally {
            // Once registered, the end callback owns the reservation, even for tick-zero failures.
            if (instance == null) reserved -= count;
            finish();
        }
        if (instance.running() || instance.endReason() == EndReason.COMPLETED) return true;
        return skip();
    }

    private boolean skip() {
        skipped++;
        return false;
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
            while (!closed && !pendingDetach.isEmpty())
                manager.stopByKey(pendingDetach.removeFirst(), EndReason.CASTER_GONE);
            if (closed) {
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

        BoundAnchor(String key, Anchor source) {
            this.key = key;
            this.source = source;
        }

        @Override public String key() { return key; }
        @Override public boolean moves() { return source.moves(); }
        @Override public AnchorPose pose() {
            return closed || pendingDetach.contains(key) ? null : source.pose();
        }
    }
}
