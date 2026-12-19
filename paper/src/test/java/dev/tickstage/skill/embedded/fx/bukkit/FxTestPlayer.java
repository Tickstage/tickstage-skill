package dev.tickstage.skill.embedded.fx.bukkit;

import dev.tickstage.skill.embedded.fx.runtime.Anchor;

import java.util.UUID;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.logging.Logger;

public final class FxTestPlayer {
    private FxTestPlayer() {}

    public static EmbeddedFx create(Function<UUID, Anchor> anchors) {
        return create(anchors, () -> 0, 1);
    }

    public static EmbeddedFx create(Function<UUID, Anchor> anchors, LongSupplier clock, int perAnchor) {
        return new EmbeddedFx(null, Logger.getAnonymousLogger(), clock, anchors, 2, perAnchor, 0);
    }
}
