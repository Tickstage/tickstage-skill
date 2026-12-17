package dev.tickstage.skill.paper.api;

import java.util.Objects;
import java.util.UUID;

/**
 * Trusted server plugin service registered through Bukkit's ServicesManager on the main thread.
 * Use TickstageSkill's API classes directly, without shading copies. Calls are synchronous.
 */
public interface SkillCombatProvider {
    /** Stable lowercase identifier, e.g. "example:combat". Duplicate registrations disable selection. */
    String id();

    /** Return a finite base value for a configured provider key. Throw if it is unavailable. */
    double attribute(UUID actor, String key);

    /**
     * Delegated mode only. Resolve and commit exactly once, honoring protection and damage events.
     * The amount is the skill formula result before any built-in defense or critical-hit rules.
     * Return unknown() when the actual outcome cannot be confirmed. No automatic retries are made.
     */
    DamageOutcome damage(UUID caster, UUID target, String skillId, double amount, String type);

    enum Outcome { APPLIED, CANCELLED, IMMUNE, UNKNOWN }

    /** Actual health loss excludes absorption and overkill. UNKNOWN requires NaN. */
    record DamageOutcome(Outcome outcome, double healthLost) {
        public DamageOutcome {
            Objects.requireNonNull(outcome);
            boolean valid = switch (outcome) {
                case APPLIED -> Double.isFinite(healthLost) && healthLost >= 0;
                case CANCELLED, IMMUNE -> healthLost == 0;
                case UNKNOWN -> Double.isNaN(healthLost);
            };
            if (!valid) throw new IllegalArgumentException("Inconsistent damage outcome");
        }

        public static DamageOutcome unknown() {
            return new DamageOutcome(Outcome.UNKNOWN, Double.NaN);
        }
    }
}
