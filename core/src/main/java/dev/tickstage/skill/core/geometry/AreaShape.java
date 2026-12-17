package dev.tickstage.skill.core.geometry;

import dev.tickstage.skill.core.projectile.Aabb;
import dev.tickstage.skill.core.projectile.Vec3;

/**
 * Closed volumes in blocks. A missing or zero direction selects nothing when an axis is
 * required. Bounds are conservative and may include points outside the volume.
 */
public sealed interface AreaShape {
    boolean contains(Vec3 origin, Vec3 direction, Vec3 point);
    Aabb bounds(Vec3 origin, Vec3 direction);

    record Sphere(double radius) implements AreaShape {
        public Sphere { dimension(radius); }

        @Override
        public boolean contains(Vec3 origin, Vec3 direction, Vec3 point) {
            return point.subtract(origin).length() <= radius;
        }

        @Override
        public Aabb bounds(Vec3 origin, Vec3 direction) {
            return centered(origin, radius, radius, radius);
        }
    }

    /** Vertical cylinder centered on the origin, with full height along Y. */
    record Cylinder(double radius, double height) implements AreaShape {
        public Cylinder {
            dimension(radius);
            dimension(height);
        }

        @Override
        public boolean contains(Vec3 origin, Vec3 direction, Vec3 point) {
            return inCylinder(point.subtract(origin), radius, height);
        }

        @Override
        public Aabb bounds(Vec3 origin, Vec3 direction) {
            return centered(origin, radius, height / 2, radius);
        }
    }

    /** A slice of a vertical cylinder, using the full opening angle in the XZ plane. */
    record Sector(double radius, double height, double angleDegrees) implements AreaShape {
        public Sector {
            dimension(radius);
            dimension(height);
            if (!(angleDegrees > 0 && angleDegrees <= 360))
                throw new IllegalArgumentException("Expected full angle in (0,360]");
        }

        private boolean valid(Vec3 direction) {
            return angleDegrees == 360 || direction != null && (direction.x() != 0 || direction.z() != 0);
        }

        @Override
        public boolean contains(Vec3 origin, Vec3 direction, Vec3 point) {
            if (!valid(direction)) return false;
            Vec3 p = point.subtract(origin);
            if (!inCylinder(p, radius, height)) return false;
            if (angleDegrees == 360 || p.x() == 0 && p.z() == 0) return true;
            double dot = direction.x() * p.x() + direction.z() * p.z();
            double cross = direction.x() * p.z() - direction.z() * p.x();
            double angle = Math.toDegrees(Math.atan2(Math.abs(cross), dot));
            return angle <= angleDegrees / 2 + Math.ulp(angleDegrees);
        }

        @Override
        public Aabb bounds(Vec3 origin, Vec3 direction) {
            return valid(direction) ? centered(origin, radius, height / 2, radius) : new Aabb(origin, origin);
        }
    }

    /** Axis-aligned box with full dimensions along X, Y and Z. */
    record Box(double width, double height, double depth) implements AreaShape {
        public Box {
            dimension(width);
            dimension(height);
            dimension(depth);
        }

        @Override
        public boolean contains(Vec3 origin, Vec3 direction, Vec3 point) {
            Vec3 p = point.subtract(origin);
            return Math.abs(p.x()) <= width / 2 && Math.abs(p.y()) <= height / 2 && Math.abs(p.z()) <= depth / 2;
        }

        @Override
        public Aabb bounds(Vec3 origin, Vec3 direction) {
            return centered(origin, width / 2, height / 2, depth / 2);
        }
    }

    /** Apex at the origin, flat base of the given radius at the end of the axis. */
    record Cone(double length, double radius) implements AreaShape {
        public Cone {
            dimension(length);
            dimension(radius);
        }

        @Override
        public boolean contains(Vec3 origin, Vec3 direction, Vec3 point) {
            if (!hasAxis(direction)) return false;
            Vec3 axis = direction.normalize();
            Vec3 p = point.subtract(origin);
            double projection = p.dot(axis);
            double tolerance = axialTolerance(length, radius);
            if (projection < 0 || projection > length + tolerance) return false;
            double localRadius = radius * Math.min(1, projection / length);
            return p.subtract(axis.multiply(projection)).length() <= localRadius + tolerance;
        }

        @Override
        public Aabb bounds(Vec3 origin, Vec3 direction) {
            return axialBounds(origin, direction, length, radius);
        }
    }

    /** A segment from the origin to the second cap center, swept by a sphere. */
    record Capsule(double length, double radius) implements AreaShape {
        public Capsule {
            dimension(length);
            dimension(radius);
        }

        @Override
        public boolean contains(Vec3 origin, Vec3 direction, Vec3 point) {
            if (!hasAxis(direction)) return false;
            Vec3 axis = direction.normalize();
            Vec3 p = point.subtract(origin);
            double projection = Math.clamp(p.dot(axis), 0, length);
            return p.subtract(axis.multiply(projection)).length() <= radius + axialTolerance(length, radius);
        }

        @Override
        public Aabb bounds(Vec3 origin, Vec3 direction) {
            return axialBounds(origin, direction, length, radius);
        }
    }

    private static void dimension(double size) {
        if (!(size > 0 && size <= 64)) throw new IllegalArgumentException("Expected dimension in (0,64]");
    }

    private static boolean inCylinder(Vec3 p, double radius, double height) {
        return Math.abs(p.y()) <= height / 2 && Math.hypot(p.x(), p.z()) <= radius;
    }

    private static boolean hasAxis(Vec3 direction) {
        return direction != null && direction.length() > 0;
    }

    private static Aabb centered(Vec3 center, double x, double y, double z) {
        var extent = new Vec3(x, y, z);
        return new Aabb(center.subtract(extent), center.add(extent));
    }

    // Axis normalization and projection can round an exact cap contact slightly outwards.
    private static double axialTolerance(double length, double radius) {
        return 4 * Math.ulp(Math.max(length, radius));
    }

    private static Aabb axialBounds(Vec3 origin, Vec3 direction, double length, double radius) {
        if (!hasAxis(direction)) return new Aabb(origin, origin);
        Vec3 end = origin.add(direction.normalize().multiply(length));
        return new Aabb(
                new Vec3(Math.min(origin.x(), end.x()), Math.min(origin.y(), end.y()), Math.min(origin.z(), end.z())),
                new Vec3(Math.max(origin.x(), end.x()), Math.max(origin.y(), end.y()), Math.max(origin.z(), end.z()))
        ).expand(radius + 2 * axialTolerance(length, radius));
    }
}
