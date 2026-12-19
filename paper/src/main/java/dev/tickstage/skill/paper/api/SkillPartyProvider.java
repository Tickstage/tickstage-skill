package dev.tickstage.skill.paper.api;

import java.util.UUID;

public interface SkillPartyProvider {
    String id();

    boolean allied(UUID caster, UUID other);
}
