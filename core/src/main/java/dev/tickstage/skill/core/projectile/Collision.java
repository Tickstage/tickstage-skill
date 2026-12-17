package dev.tickstage.skill.core.projectile;

import java.util.Objects;
import java.util.UUID;

/** Fraction along the queried segment, with null target for terrain. */
public record Collision(double fraction, UUID target) {
    public Collision {
        if (!(fraction >= 0 && fraction <= 1)) throw new IllegalArgumentException("Expected fraction in [0,1]");
    }

    public static Collision block(double fraction) { return new Collision(fraction, null); }
    public static Collision hit(double fraction, UUID target) {
        return new Collision(fraction, Objects.requireNonNull(target));
    }
}
