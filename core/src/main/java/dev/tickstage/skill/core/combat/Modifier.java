package dev.tickstage.skill.core.combat;

import dev.tickstage.skill.core.Skill;

/** Addition is signed and scaling is nonnegative. Both must be finite. Scaling by 1 is neutral. */
public record Modifier(String key, double add, double multiplier) {
    public Modifier {
        Skill.checkId(key);
        if (!Double.isFinite(add) || !Double.isFinite(multiplier) || multiplier < 0)
            throw new IllegalArgumentException("Invalid modifier for " + key);
    }
}
