package dev.tickstage.skill.paper;

import dev.tickstage.skill.paper.api.TickstageFxApi;
import studio.fx.player.bukkit.EmbeddedFx;
import studio.fx.player.format.Playback;

import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

final class PaperFxService implements TickstageFxApi {
    private final BooleanSupplier primaryThread;
    private EmbeddedFx playback;
    private Supplier<Map<String, Playback>> catalog;

    PaperFxService(EmbeddedFx playback, Supplier<Map<String, Playback>> catalog, BooleanSupplier primaryThread) {
        this.playback = Objects.requireNonNull(playback);
        this.catalog = Objects.requireNonNull(catalog);
        this.primaryThread = Objects.requireNonNull(primaryThread);
    }

    @Override
    public Start start(UUID anchor, String effectId, boolean hold) {
        checkThread();
        if (playback == null) return new Start(Result.CLOSED, null);
        var effect = effectId == null ? null : catalog.get().get(effectId);
        if (effect == null) return new Start(Result.UNKNOWN_EFFECT, null);
        if (anchor == null) return new Start(Result.UNAVAILABLE, null);
        return started(playback.start(effect, anchor, hold));
    }

    @Override
    public Start startAt(UUID owner, String effectId, UUID world, double x, double y, double z,
                         float yaw, boolean hold) {
        checkThread();
        if (playback == null) return new Start(Result.CLOSED, null);
        var effect = effectId == null ? null : catalog.get().get(effectId);
        if (effect == null) return new Start(Result.UNKNOWN_EFFECT, null);
        if (owner == null || world == null) return new Start(Result.UNAVAILABLE, null);
        return started(playback.startAt(effect, owner, world, x, y, z, yaw, hold));
    }

    private Start started(UUID instanceId) {
        // A spawn callback can disable the plugin before synchronous playback returns.
        if (playback == null) return new Start(Result.CLOSED, null);
        return new Start(instanceId == null ? Result.UNAVAILABLE : Result.ACCEPTED, instanceId);
    }

    @Override
    public boolean active(UUID instanceId) {
        checkOpen();
        return playback.active(instanceId);
    }

    @Override
    public boolean stop(UUID instanceId) {
        checkOpen();
        return playback.stop(instanceId);
    }

    @Override
    public Set<String> effectIds() {
        checkOpen();
        return Set.copyOf(catalog.get().keySet());
    }

    @Override
    public int activeInstances() {
        checkOpen();
        return playback.size();
    }

    void close() {
        checkThread();
        // The host owns the player, including instances started by other callers.
        playback = null;
        catalog = null;
    }

    private void checkOpen() {
        checkThread();
        if (playback == null) throw new IllegalStateException("FX service closed");
    }

    private void checkThread() {
        if (!primaryThread.getAsBoolean()) throw new IllegalStateException("FX API requires the primary server thread");
    }
}
