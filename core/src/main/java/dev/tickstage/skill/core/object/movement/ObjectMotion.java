package dev.tickstage.skill.core.object.movement;

import dev.tickstage.skill.core.projectile.Vec3;

/**
 * Fixed-tick positions in world space. Callers supply the current anchor/target and keep their
 * own clock and collision policy. Distances are in blocks, speeds in blocks per tick.
 */
public final class ObjectMotion {
    private ObjectMotion() {}

    /** Slot zero starts on +X. Positive angles rotate towards +Z around the current center. */
    public static Vec3 orbit(Vec3 center, int slot, int count, long age,
                             double radius, double height, double degreesPerTick) {
        return spiral(center, slot, count, age, radius, height, degreesPerTick, 0, 0);
    }

    /** Sample directly from age, without accumulating integration drift. A shrinking radius stops at zero. */
    public static Vec3 spiral(Vec3 center, int slot, int count, long age,
                              double radius, double height, double degreesPerTick,
                              double radialPerTick, double risePerTick) {
        checkSlot(slot, count);
        if (age < 0) throw new IllegalArgumentException("Negative motion age");
        nonnegative(radius);
        double r = Math.max(0, radius + age * radialPerTick);
        double degrees = 360.0 * slot / count + ((degreesPerTick % 360) * age) % 360;
        double angle = Math.toRadians(degrees);
        return new Vec3(center.x() + r * StrictMath.cos(angle), center.y() + height + age * risePerTick,
                center.z() + r * StrictMath.sin(angle));
    }

    /** Horizontal line centered on the anchor. Higher slots are on the right in Minecraft yaw coordinates. */
    public static Vec3 formation(Vec3 center, Vec3 forward, int slot, int count, double spacing, double height) {
        checkSlot(slot, count);
        nonnegative(spacing);
        double h = Math.hypot(forward.x(), forward.z());
        // Same horizontal basis as Aim.offset when looking straight up or down.
        double rightX = h == 0 ? -1 : -forward.z() / h;
        double rightZ = h == 0 ? 0 : forward.x() / h;
        double offset = (slot - (count - 1) * 0.5) * spacing;
        return new Vec3(center.x() + offset * rightX, center.y() + height, center.z() + offset * rightZ);
    }

    /** Cubic segment, with normalized time including both endpoints. */
    public static Vec3 bezier(Vec3 start, Vec3 c1, Vec3 c2, Vec3 end, double t) {
        if (!(t >= 0 && t <= 1)) throw new IllegalArgumentException("Expected t in [0,1]");
        if (t == 0) return start;
        if (t == 1) return end;
        double u = 1 - t;
        double a = u * u * u, b = 3 * u * u * t, c = 3 * u * t * t, d = t * t * t;
        return new Vec3(a * start.x() + b * c1.x() + c * c2.x() + d * end.x(),
                a * start.y() + b * c1.y() + c * c2.y() + d * end.y(),
                a * start.z() + b * c1.z() + c * c2.z() + d * end.z());
    }

    /** Move directly towards the current anchor, never past it. */
    public static Vec3 recall(Vec3 position, Vec3 target, double speed) {
        nonnegative(speed);
        if (speed == 0) return position;
        Vec3 offset = target.subtract(position);
        double distance = offset.length();
        return distance <= speed ? target : position.add(offset.multiply(speed / distance));
    }

    /**
     * Turn by at most turnDegrees from the previous displacement. A stationary object starts
     * aimed at the target. A nearby target outside the turn cone cannot cause a backwards snap.
     */
    public static Vec3 seek(Vec3 position, Vec3 velocity, Vec3 target, double speed, double turnDegrees) {
        nonnegative(speed);
        if (!(turnDegrees >= 0 && turnDegrees <= 180))
            throw new IllegalArgumentException("Expected turn in [0,180]");
        if (speed == 0) return position;
        if (turnDegrees == 180 || velocity.length() == 0) return recall(position, target, speed);
        Vec3 offset = target.subtract(position);
        double distance = offset.length();
        if (distance == 0) return position;
        Vec3 heading = velocity.normalize();
        if (turnDegrees == 0 && heading.dot(offset) <= 0) return position.add(heading.multiply(speed));
        Vec3 goal = offset.normalize();
        Vec3 normal = cross(heading, goal);
        double limit = Math.toRadians(turnDegrees);
        if (StrictMath.atan2(normal.length(), heading.dot(goal)) <= limit)
            return distance <= speed ? target : position.add(goal.multiply(speed));
        if (turnDegrees == 0) return position.add(heading.multiply(speed));
        if (normal.length() == 0) {
            // Antiparallel vectors have no unique turn plane.
            normal = cross(heading, Math.abs(heading.y()) < 0.9 ? new Vec3(0, 1, 0) : new Vec3(1, 0, 0));
        }
        Vec3 tangent = cross(normal.normalize(), heading);
        Vec3 next = heading.multiply(StrictMath.cos(limit)).add(tangent.multiply(StrictMath.sin(limit)));
        return position.add(next.normalize().multiply(speed));
    }

    /** Approach a requested speed by at most delta per tick, without crossing it. */
    public static double accelerate(double speed, double targetSpeed, double delta) {
        nonnegative(speed);
        nonnegative(targetSpeed);
        nonnegative(delta);
        return speed < targetSpeed ? Math.min(targetSpeed, speed + delta) : Math.max(targetSpeed, speed - delta);
    }

    private static Vec3 cross(Vec3 a, Vec3 b) {
        return new Vec3(a.y() * b.z() - a.z() * b.y(), a.z() * b.x() - a.x() * b.z(),
                a.x() * b.y() - a.y() * b.x());
    }

    private static void checkSlot(int slot, int count) {
        if (slot < 0 || slot >= count) throw new IllegalArgumentException("Expected slot in [0,count)");
    }

    private static void nonnegative(double n) {
        if (!(n >= 0 && Double.isFinite(n))) throw new IllegalArgumentException("Expected finite nonnegative value");
    }
}
