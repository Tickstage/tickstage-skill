package dev.tickstage.skill.core;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Called synchronously on the thread owning the engine. No live game objects escape. */
public interface CombatWorld {
    boolean active(UUID actor);

    /** Apply range, visibility and relationship checks from the current origin. */
    boolean canTarget(UUID caster, UUID from, UUID target, double range);

    /** Same checks as canTarget, with stable tie breaking and no repeated targets. */
    Optional<UUID> nearestEnemy(UUID caster, UUID from, double radius, Set<UUID> excluded);

    /** Return a finite value or throw for unsupported or unavailable attributes. */
    double attribute(UUID actor, String key);

    /** Commit once. A result without confirmation must never cause an automatic retry. */
    DamageResult damage(DamageRequest request);

    void fx(String id, UUID from, UUID target);

    default void onError(UUID caster, String skillId, RuntimeException error) {
        System.getLogger(CombatWorld.class.getName()).log(System.Logger.Level.WARNING,
                "Skill " + skillId + " failed for " + caster, error);
    }
}
