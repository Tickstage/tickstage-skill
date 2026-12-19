package dev.tickstage.skill.core;

import dev.tickstage.skill.core.combat.Attributes;
import dev.tickstage.skill.core.combat.DamagePipeline;
import dev.tickstage.skill.core.projectile.Aim;
import dev.tickstage.skill.core.projectile.ProjectileWorld;
import dev.tickstage.skill.core.geometry.AreaQuery;
import dev.tickstage.skill.core.geometry.GroundPoint;
import dev.tickstage.skill.core.geometry.AreaShape;
import dev.tickstage.skill.core.motion.MotionWorld;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Called synchronously on the thread owning the engine. No live game objects escape. */
public interface CombatWorld {
    boolean active(UUID actor);

    /** Rechecked just before charging costs, including after a windup. */
    default boolean combatAvailable() { return true; }

    /** A host with multiple attribute sources can gate just the dependencies of this skill. */
    default boolean combatAvailable(Skill skill) { return combatAvailable(); }

    /**
     * Hosts may check profile readiness for known actors at admission and before release.
     * The target is the caster for self skills and null for aimed and ground-point skills.
     */
    default boolean combatAvailable(Skill skill, UUID caster, UUID target) {
        return combatAvailable(skill);
    }

    /** Fail closed if a required action or its exact parameter contract is unavailable. */
    default boolean extensionAvailable(ExtensionSignature signature) { return false; }

    /** Synchronous, at most once per reached action. Never retry a provider after a failure. */
    default void extension(ExtensionCall call) {
        throw new UnsupportedOperationException("Missing extension " + call.signature().id());
    }

    /** Apply range, visibility and relationship checks from the current origin. */
    boolean canTarget(UUID caster, UUID from, UUID target, double range);

    /** Direct support requires a distinct ally, current range and line of sight. */
    default boolean canAssist(UUID caster, UUID target, double range) { return false; }

    /** Same checks as canTarget, with stable tie breaking and no repeated targets. */
    Optional<UUID> nearestEnemy(UUID caster, UUID from, double radius, Set<UUID> excluded);

    /** Return a finite value or throw for unsupported or unavailable attributes. */
    double attribute(UUID actor, String key);

    /** Commit once. A result without confirmation must never cause an automatic retry. */
    DamageResult damage(DamageRequest request);

    /** Choose one resolver and one committing backend for this engine. */
    default DamagePipeline damagePipeline(Attributes attributes) {
        return new DamagePipeline(this::damage);
    }

    /** Optional for test worlds that only implement instantaneous combat. */
    default ProjectileWorld projectileWorld() { return null; }

    /** Select the first visible upper surface. Never load terrain to complete a cast. */
    default Optional<GroundPoint> pickGround(UUID caster, double range) { return Optional.empty(); }

    /** Before payment the original position must still be reachable, even after turning away. */
    default boolean canReachGround(UUID caster, GroundPoint point, double range) { return false; }

    /** After release, only world and terrain availability matter. */
    default boolean pointActive(UUID caster, GroundPoint point) { return false; }

    /** Return a stoppable instance for a held effect, or null for one-shot or unavailable visuals. */
    default UUID pointFx(Action.Fx effect, UUID caster, GroundPoint point, boolean hold) { return null; }

    /** Start once per zone. The returned handle belongs only to this zone, even for the same skill ID. */
    default UUID startZoneFx(Action.Fx effect, UUID caster, UUID center, GroundPoint point) {
        return point == null ? startPreparationFx(effect, caster, center) : pointFx(effect, caster, point, true);
    }

    default void stopZoneFx(UUID instance) { stopPreparationFx(instance); }

    /** Draw one horizontal outline per sample, independent of how many actors are inside. */
    default void zoneBoundary(UUID caster, UUID center, GroundPoint point,
                              AreaShape shape) {}

    /** A host can support directed area attacks even without a flight simulator. */
    default Optional<Aim> aim(UUID caster) {
        var projectiles = projectileWorld();
        return projectiles == null ? Optional.empty() : projectiles.aim(caster);
    }

    /** Invoked only on transitions into and out of movement control. */
    default void movementControlsChanged() {}

    default MotionWorld motionWorld() { return MotionWorld.NONE; }

    default AreaQuery areas() { throw new UnsupportedOperationException("Missing area queries"); }

    /** Request healing through the host so cancellation and caps remain authoritative. */
    default void heal(UUID source, UUID recipient, double amount) {
        throw new UnsupportedOperationException("Missing healing backend");
    }

    /** Hosts with compiled assets receive the exact version linked when the skill was loaded. */
    default void fx(Action.Fx effect, UUID from, UUID target) {
        fx(effect.id(), from, target);
    }

    /** The original caster can differ from the last bounce or area origin. */
    default void fx(Action.Fx effect, UUID caster, UUID from, UUID target) {
        fx(effect, from, target);
    }

    /** Optional stoppable playback for an already released effect. */
    default UUID releasedFx(Action.Fx effect, UUID caster, UUID from, UUID target) {
        fx(effect, caster, from, target);
        return null;
    }
    default boolean fxActive(UUID instance) { return false; }

    void fx(String id, UUID from, UUID target);

    /** A null handle denotes a one-shot or unavailable visual. Never return a live game object. */
    default UUID startPreparationFx(Action.Fx effect, UUID caster, UUID anchor) {
        fx(effect, caster, anchor);
        return null;
    }

    default void stopPreparationFx(UUID instance) {}

    default void onError(UUID caster, String skillId, RuntimeException error) {
        System.getLogger(CombatWorld.class.getName()).log(System.Logger.Level.WARNING,
                "Skill " + skillId + " failed for " + caster, error);
    }
}
