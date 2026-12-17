package dev.tickstage.skill.core;

import java.util.Objects;

/** healthLost is actual health loss, excluding absorption and overkill. */
public record DamageResult(Outcome outcome, double healthLost) {
    public enum Outcome { APPLIED, CANCELLED, IMMUNE, UNKNOWN }

    public DamageResult {
        Objects.requireNonNull(outcome);
        boolean valid = switch (outcome) {
            case UNKNOWN -> Double.isNaN(healthLost);
            case CANCELLED, IMMUNE -> healthLost == 0;
            case APPLIED -> Double.isFinite(healthLost) && healthLost >= 0;
        };
        if (!valid) throw new IllegalArgumentException("Inconsistent damage result");
    }

    public static DamageResult unknown() {
        return new DamageResult(Outcome.UNKNOWN, Double.NaN);
    }
}
