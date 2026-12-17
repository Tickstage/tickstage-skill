package studio.fx.player.bukkit;

import studio.fx.player.runtime.Anchor;

import java.util.UUID;
import java.util.function.Function;
import java.util.logging.Logger;

/** Access the package-local player constructor for empty timelines without a running server. */
public final class FxTestPlayer {
    private FxTestPlayer() {}

    public static EmbeddedFx create(Function<UUID, Anchor> anchors) {
        return new EmbeddedFx(null, Logger.getAnonymousLogger(), () -> 0, anchors, 2, 1, 0);
    }
}
