package dev.tickstage.skill.core.motion;

import java.util.Objects;

/** Distance in blocks over the whole motion. Easing maps elapsed time to cumulative progress. */
public record MotionSpec(Kind kind, double distance, int durationTicks, Easing easing) {
    public enum Kind { KNOCKBACK, PULL, DASH }

    public enum Easing {
        LINEAR, EASE_IN, EASE_OUT, EASE_IN_OUT;

        double progress(double t) {
            return switch (this) {
                case LINEAR -> t;
                case EASE_IN -> t * t;
                case EASE_OUT -> t * (2 - t);
                case EASE_IN_OUT -> t * t * (3 - 2 * t);
            };
        }
    }

    public MotionSpec {
        Objects.requireNonNull(kind);
        Objects.requireNonNull(easing);
        if (!(distance > 0 && distance <= 32)) throw new IllegalArgumentException("Expected distance in (0,32]");
        if (durationTicks < 1 || durationTicks > 200) throw new IllegalArgumentException("Expected 1..200 motion ticks");
    }
}
