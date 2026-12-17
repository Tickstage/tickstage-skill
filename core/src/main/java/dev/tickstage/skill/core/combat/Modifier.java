package dev.tickstage.skill.core.combat;

import dev.tickstage.skill.core.Skill;

/** Use 0 for no addition and 1 for no scaling. */
public record Modifier(String key, double add, double multiplier) {
    public Modifier {
        Skill.checkId(key);
        if (!Double.isFinite(add) || !Double.isFinite(multiplier) || multiplier < 0)
            throw new IllegalArgumentException("Invalid modifier for " + key);
    }
}
