package dev.tickstage.skill.core;

import java.util.Objects;
import java.util.UUID;

public record DamageRequest(UUID caster, UUID target, String skillId, double amount, String type,
                            long castId, long objectId, boolean mobPlayers, boolean critical) {
    public DamageRequest(UUID caster, UUID target, String skillId, double amount, String type,
                         long castId, long objectId, boolean mobPlayers) {
        this(caster, target, skillId, amount, type, castId, objectId, mobPlayers, false);
    }

    public DamageRequest(UUID caster, UUID target, String skillId, double amount, String type, long castId, long objectId) {
        this(caster, target, skillId, amount, type, castId, objectId, false);
    }

    public DamageRequest(UUID caster, UUID target, String skillId, double amount, String type) {
        this(caster, target, skillId, amount, type, 0, 0);
    }

    public DamageRequest {
        Objects.requireNonNull(caster);
        Objects.requireNonNull(target);
        Skill.checkId(skillId);
        Skill.checkId(type);
        if (!Double.isFinite(amount) || amount <= 0) throw new IllegalArgumentException("Invalid damage");
    }
}
