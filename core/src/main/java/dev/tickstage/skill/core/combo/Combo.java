package dev.tickstage.skill.core.combo;

import dev.tickstage.skill.core.Skill;

import java.util.List;

public record Combo(String id, List<Step> steps) {
    public Combo {
        Skill.checkId(id);
        steps = List.copyOf(steps);
        if (steps.size() < 2 || steps.size() > 16)
            throw new IllegalArgumentException("Expected 2..16 combo steps");
    }

    /** The next input can arrive through the last tick of this step's window, inclusive. */
    public record Step(String skillId, int windowTicks) {
        public Step {
            Skill.checkId(skillId);
            if (windowTicks < 1 || windowTicks > 1200)
                throw new IllegalArgumentException("Expected a combo window of 1..1200 ticks");
        }
    }
}
