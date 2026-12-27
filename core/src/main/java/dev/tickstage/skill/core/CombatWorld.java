package dev.tickstage.skill.core;

import dev.tickstage.skill.core.combat.Attributes;
import dev.tickstage.skill.core.combat.DamagePipeline;
import dev.tickstage.skill.core.projectile.Aim;
import dev.tickstage.skill.core.projectile.ProjectileWorld;
import dev.tickstage.skill.core.geometry.AreaQuery;
import dev.tickstage.skill.core.geometry.GroundPoint;
import dev.tickstage.skill.core.geometry.AreaShape;
import dev.tickstage.skill.core.zone.ZoneSpec;
import dev.tickstage.skill.core.motion.MotionWorld;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface CombatWorld {
    boolean active(UUID actor);
    default Runnable startTimeline(String id,CastHandle handle,UUID target) { return null; }

    /** A configured socket is mandatory. Never substitute the host center. */
    default Optional<dev.tickstage.skill.core.projectile.Vec3> locator(UUID actor, String name) {
        return Optional.empty();
    }

    default CombatAnimation combatAnimation(UUID actor, String clip) { return null; }

    default void telegraph(UUID caster, GroundPoint point, Aim aim, AreaShape shape) {}

    /** One visual per cast step or zone. Refresh never restarts its lifetime. */
    interface AreaVisual extends AutoCloseable {
        void refresh();
        @Override default void close() {}
    }

    default AreaVisual warning(UUID caster, GroundPoint point, Aim aim, AreaShape shape, int ticks) {
        return () -> telegraph(caster, point, aim, shape);
    }

    default AreaVisual boundary(UUID caster, UUID center, GroundPoint point, ZoneSpec spec) {
        return spec.fx() != null && spec.fx().id().equals(Action.Fx.BOUNDARY)
                ? () -> zoneBoundary(caster, center, point, spec.shape()) : null;
    }

    default void areaImpact(UUID caster, UUID center, UUID target, GroundPoint point, Aim aim, Action.Area area) {}

    default boolean combatAvailable() { return true; }

    default boolean combatAvailable(Skill skill) { return combatAvailable(); }

    default boolean combatAvailable(Skill skill, UUID caster, UUID target) {
        return combatAvailable(skill);
    }

    default boolean extensionAvailable(ExtensionSignature signature) { return false; }

    default void extension(ExtensionCall call) {
        throw new UnsupportedOperationException("Missing extension " + call.signature().id());
    }

    boolean canTarget(UUID caster, UUID from, UUID target, double range);

    default boolean canTargetPlayer(UUID caster, UUID target, double range) {
        return canTarget(caster, caster, target, range);
    }

    default boolean canAssist(UUID caster, UUID target, double range) { return false; }

    Optional<UUID> nearestEnemy(UUID caster, UUID from, double radius, Set<UUID> excluded);

    double attribute(UUID actor, String key);

    DamageResult damage(DamageRequest request);

    default DamagePipeline damagePipeline(Attributes attributes) {
        return new DamagePipeline(this::damage);
    }

    default ProjectileWorld projectileWorld() { return null; }

    default Optional<GroundPoint> impactPoint(UUID caster, dev.tickstage.skill.core.projectile.Vec3 position) {
        return Optional.empty();
    }

    default Optional<GroundPoint> pickGround(UUID caster, double range) { return Optional.empty(); }

    default boolean canReachGround(UUID caster, GroundPoint point, double range) { return false; }

    default boolean pointActive(UUID caster, GroundPoint point) { return false; }

    default UUID pointFx(Action.Fx effect, UUID caster, GroundPoint point, boolean hold) { return null; }

    default UUID startZoneFx(Action.Fx effect, UUID caster, UUID center, GroundPoint point) {
        return point == null ? startPreparationFx(effect, caster, center) : pointFx(effect, caster, point, true);
    }

    default void stopZoneFx(UUID instance) { stopPreparationFx(instance); }

    default void zoneBoundary(UUID caster, UUID center, GroundPoint point,
                              AreaShape shape) {}

    default Optional<Aim> aim(UUID caster) {
        var projectiles = projectileWorld();
        return projectiles == null ? Optional.empty() : projectiles.aim(caster);
    }

    default void movementControlsChanged() {}

    default MotionWorld motionWorld() { return MotionWorld.NONE; }

    default AreaQuery areas() { throw new UnsupportedOperationException("Missing area queries"); }

    default void heal(UUID source, UUID recipient, double amount) {
        throw new UnsupportedOperationException("Missing healing backend");
    }

    default void fx(Action.Fx effect, UUID from, UUID target) {
        fx(effect.id(), from, target);
    }

    default void fx(Action.Fx effect, UUID caster, UUID from, UUID target) {
        fx(effect, from, target);
    }

    default UUID releasedFx(Action.Fx effect, UUID caster, UUID from, UUID target) {
        fx(effect, caster, from, target);
        return null;
    }
    default UUID flightFx(Action.Fx effect, UUID caster,
                          java.util.function.Supplier<dev.tickstage.skill.core.projectile.ProjectileState> state) {
        return null;
    }

    default boolean fxActive(UUID instance) { return false; }

    void fx(String id, UUID from, UUID target);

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
