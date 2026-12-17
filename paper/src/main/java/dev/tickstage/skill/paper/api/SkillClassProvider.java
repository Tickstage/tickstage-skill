package dev.tickstage.skill.paper.api;

import java.util.UUID;

/**
 * Register through Bukkit's ServicesManager on the primary server thread.
 * Both methods are synchronous, read-only callbacks. Use locally available data only.
 * Do not block, perform I/O, change game state or call back into skill activation.
 */
public interface SkillClassProvider {
    /** Stable lowercase service ID, for example "example:classes". */
    String id();

    /**
     * The player's current class ID, or null when the player has no class.
     * Throw if the profile is unavailable. Invalid IDs and failures reject class-dependent input.
     */
    String currentClass(UUID player);
}
