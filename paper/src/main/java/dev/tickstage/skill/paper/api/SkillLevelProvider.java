package dev.tickstage.skill.paper.api;

import java.util.UUID;

public interface SkillLevelProvider {
    String id();

    int level(UUID player, String skillId);
}
