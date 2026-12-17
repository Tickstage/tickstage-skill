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
    public Result play(UUID anchor, String effectId) {
        checkThread();
        if (playback == null) return Result.CLOSED;
        var effect = effectId == null ? null : catalog.get().get(effectId);
        if (effect == null) return Result.UNKNOWN_EFFECT;
        if (anchor == null) return Result.UNAVAILABLE;
        boolean accepted = playback.play(effect, anchor);
        // A spawn callback can disable the plugin before synchronous playback returns.
        if (playback == null) return Result.CLOSED;
        return accepted ? Result.ACCEPTED : Result.UNAVAILABLE;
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
