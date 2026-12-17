package dev.tickstage.skill.core;

import java.util.Objects;
import java.util.UUID;

public record DamageRequest(UUID caster, UUID target, String skillId, double amount, String type) {
    public DamageRequest {
        Objects.requireNonNull(caster);
        Objects.requireNonNull(target);
        Skill.checkId(skillId);
        Skill.checkId(type);
        if (!Double.isFinite(amount) || amount <= 0) throw new IllegalArgumentException("Invalid damage");
    }
}
