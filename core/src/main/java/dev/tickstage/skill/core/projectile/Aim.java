package dev.tickstage.skill.core.projectile;

import java.util.Objects;

/** Immutable firing pose in world coordinates. Angles are relative to the current sight line. */
public record Aim(Vec3 origin, Vec3 direction) {
    public Aim {
        Objects.requireNonNull(origin);
        direction = direction.normalize();
    }

    /** Positive yaw is right, positive pitch is down. Exact vertical aim uses a fixed horizontal basis. */
    public Vec3 offset(double yaw, double pitch) {
        if (yaw == 0 && pitch == 0) return direction;
        double h = Math.hypot(direction.x(), direction.z());
        double x = h == 0 ? 0 : direction.x() / h;
        double z = h == 0 ? 1 : direction.z() / h;
        double yawRad = Math.toRadians(yaw), pitchRad = Math.toRadians(pitch);
        double right = Math.sin(yawRad) * Math.cos(pitchRad);
        double down = Math.sin(pitchRad);
        double forward = Math.cos(yawRad) * Math.cos(pitchRad);
        double along = forward * h + down * direction.y();
        return new Vec3(along * x - right * z, forward * direction.y() - down * h, along * z + right * x);
    }
}
