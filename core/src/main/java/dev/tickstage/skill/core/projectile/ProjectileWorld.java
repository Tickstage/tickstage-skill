package dev.tickstage.skill.core.projectile;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface ProjectileWorld {
    boolean active(UUID actor);

    /** Snapshot of the firing pose. Empty when directional casts are unavailable. */
    default Optional<Aim> aim(UUID actor) { return Optional.empty(); }

    /** Empty if the tracking target is no longer available. */
    Optional<Vec3> position(UUID actor);

    /** Closest eligible contact, with terrain winning ties. Excludes owner and previous hits. */
    Optional<Collision> trace(UUID owner, Vec3 from, Vec3 to, double radius, Set<UUID> excluded);

    /** Return trips test terrain only, never damage or stop on another entity. */
    default boolean obstructed(UUID owner, Vec3 from, Vec3 to, double radius) {
        return trace(owner, from, to, radius, Set.of()).filter(hit -> hit.target() == null).isPresent();
    }

    default void trail(UUID owner, Vec3 from, Vec3 to) {}

    default void onProjectileError(UUID owner, long id, RuntimeException error) {
        System.getLogger(ProjectileWorld.class.getName()).log(System.Logger.Level.WARNING,
                "Projectile " + id + " failed for " + owner, error);
    }
}
