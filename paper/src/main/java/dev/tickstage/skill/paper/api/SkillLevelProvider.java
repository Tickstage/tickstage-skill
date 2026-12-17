package dev.tickstage.skill.paper.api;

import java.util.UUID;

/**
 * Register through Bukkit's ServicesManager on the primary server thread.
 * Both methods are synchronous, read-only callbacks. Use locally available data only.
 * Do not block, perform I/O, change game state or call back into skill activation.
 */
public interface SkillLevelProvider {
    /** Stable lowercase service ID, for example "example:levels". */
    String id();

    /**
     * Return zero for a locked skill, or the player's current level from 1 to the skill's maximum.
     * Throw if the level is unavailable. Invalid levels and exceptions prevent activation.
     */
    int level(UUID player, String skillId);
}
