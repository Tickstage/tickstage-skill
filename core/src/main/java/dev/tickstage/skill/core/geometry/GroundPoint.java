package dev.tickstage.skill.core.geometry;

import dev.tickstage.skill.core.projectile.Vec3;
import java.util.Objects;
import java.util.UUID;

/** Top surface hit. The original yaw is retained for fixed visual effects. */
public record GroundPoint(UUID world, Vec3 position, float yaw) {
    public GroundPoint {
        Objects.requireNonNull(world);
        Objects.requireNonNull(position);
        if (!Float.isFinite(yaw)) throw new IllegalArgumentException("Invalid point yaw");
    }

    /** Move only the line-of-sight origin off the supporting collision surface. */
    public Vec3 above() { return position.add(new Vec3(0, 0.0001, 0)); }
}
