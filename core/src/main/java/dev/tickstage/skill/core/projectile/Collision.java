package dev.tickstage.skill.core.projectile;

import java.util.Objects;
import java.util.UUID;

public record Collision(double fraction, UUID target, boolean unavailable) {
    public Collision(double fraction, UUID target) {
        this(fraction, target, false);
    }

    /** Stop tracing at an unavailable boundary without triggering block impact effects. */
    public static Collision unavailable(double fraction) { return new Collision(fraction, null, true); }

    public Collision {
        if (unavailable && target != null) throw new IllegalArgumentException("Unavailable boundary has no target");
        if (!(fraction >= 0 && fraction <= 1)) throw new IllegalArgumentException("Expected fraction in [0,1]");
    }

    public static Collision block(double fraction) { return new Collision(fraction, null); }
    public static Collision hit(double fraction, UUID target) {
        return new Collision(fraction, Objects.requireNonNull(target));
    }
}
