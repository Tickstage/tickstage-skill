package dev.tickstage.skill.paper.api;

import java.util.UUID;

/**
 * Register through Bukkit's ServicesManager on the primary server thread.
 * Both callbacks are synchronous and read-only. Use locally available data only.
 * Do not block, perform I/O, change game state or call back into skill activation or party queries.
 */
public interface SkillPartyProvider {
    /** Stable lowercase service ID, for example "example:parties". */
    String id();

    /**
     * Return true only when the other player is an ally of the caster.
     * The two UUIDs are distinct. TickstageSkill handles self inclusion and target eligibility.
     * Return false for nonmembers and throw if membership cannot be determined.
     */
    boolean allied(UUID caster, UUID other);
}
