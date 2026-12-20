package dev.tickstage.skill.core.projectile;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface ProjectileWorld {
    boolean active(UUID actor);

    default Optional<Aim> aim(UUID actor) { return Optional.empty(); }

    default Optional<Vec3> locator(UUID actor, String name) { return Optional.empty(); }

    Optional<Vec3> position(UUID actor);

    Optional<Collision> trace(UUID owner, Vec3 from, Vec3 to, double radius, Set<UUID> excluded);

    default Optional<Collision> tracePlayers(UUID owner, Vec3 from, Vec3 to, double radius, Set<UUID> excluded,
                                               java.util.function.Predicate<UUID> permit) {
        return trace(owner, from, to, radius, excluded).filter(hit -> hit.target() == null || permit.test(hit.target()));
    }

    default double terrainFraction(UUID owner, Vec3 from, Vec3 to, double radius) {
        return trace(owner, from, to, radius, Set.of()).filter(hit -> hit.target() == null)
                .map(Collision::fraction).orElse(Double.POSITIVE_INFINITY);
    }

    default boolean obstructed(UUID owner, Vec3 from, Vec3 to, double radius) {
        return terrainFraction(owner, from, to, radius) <= 1;
    }

    default void trail(UUID owner, Vec3 from, Vec3 to) {}

    default void onProjectileError(UUID owner, long id, RuntimeException error) {
        System.getLogger(ProjectileWorld.class.getName()).log(System.Logger.Level.WARNING,
                "Projectile " + id + " failed for " + owner, error);
    }
}
