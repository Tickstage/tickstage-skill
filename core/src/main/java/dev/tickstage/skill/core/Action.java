package dev.tickstage.skill.core;

import java.util.List;
import java.util.Objects;

public sealed interface Action {
    record Damage(Formula amount, String type) implements Action {
        public Damage {
            Objects.requireNonNull(amount);
            Skill.checkId(type);
        }
    }

    record Fx(String id) implements Action {
        public Fx { Skill.checkId(id); }
    }

    record Delay(int ticks) implements Action {
        public Delay { Skill.checkTicks(ticks, 1); }
    }

    record Repeat(int count, int intervalTicks, List<Action> effects) implements Action {
        public Repeat {
            if (count < 1 || count > 64) throw new IllegalArgumentException("Expected 1..64 repeats");
            Skill.checkTicks(intervalTicks, 1);
            effects = immediate(effects);
        }
    }

    record Chain(int maxTargets, double radius, int intervalTicks, List<Action> effects) implements Action {
        public Chain {
            if (maxTargets < 1 || maxTargets > 16) throw new IllegalArgumentException("Expected 1..16 targets");
            Skill.checkRange(radius);
            Skill.checkTicks(intervalTicks, 1);
            effects = immediate(effects);
        }
    }

    private static List<Action> immediate(List<Action> effects) {
        var copy = List.copyOf(effects);
        if (copy.isEmpty() || copy.size() > 16) throw new IllegalArgumentException("Expected 1..16 effects");
        for (Action effect : copy) {
            if (!(effect instanceof Fx || effect instanceof Damage))
                throw new IllegalArgumentException("Only damage and fx are allowed here");
        }
        return copy;
    }
}
