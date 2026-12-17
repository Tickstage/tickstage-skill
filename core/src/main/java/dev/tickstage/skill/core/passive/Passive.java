package dev.tickstage.skill.core.passive;

import dev.tickstage.skill.core.Skill;

import java.util.Objects;

public record Passive(String id, PassiveTrigger trigger, String skillId) {
    public Passive {
        Skill.checkId(id);
        Objects.requireNonNull(trigger);
        Skill.checkId(skillId);
    }
}
