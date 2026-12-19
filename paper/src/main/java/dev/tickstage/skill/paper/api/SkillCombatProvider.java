package dev.tickstage.skill.paper.api;

import java.util.Objects;
import java.util.UUID;

public interface SkillCombatProvider {
    String id();

    double attribute(UUID actor, String key);

    DamageOutcome damage(UUID caster, UUID target, String skillId, double amount, String type);

    enum Outcome { APPLIED, CANCELLED, IMMUNE, UNKNOWN }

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
