package dev.tickstage.skill.core.projectile;

public record Vec3(double x, double y, double z) {
    public Vec3 {
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z))
            throw new IllegalArgumentException("Expected finite coordinates");
    }

    public Vec3 add(Vec3 v) { return new Vec3(x + v.x, y + v.y, z + v.z); }
    public Vec3 subtract(Vec3 v) { return new Vec3(x - v.x, y - v.y, z - v.z); }
    public Vec3 multiply(double k) { return new Vec3(x * k, y * k, z * k); }
    public double dot(Vec3 v) { return x * v.x + y * v.y + z * v.z; }
    public double length() { return Math.hypot(Math.hypot(x, y), z); }

    public Vec3 normalize() {
        double length = length();
        if (length == 0 || !Double.isFinite(length)) throw new IllegalArgumentException("Invalid direction");
        return new Vec3(x / length, y / length, z / length);
    }

    private Vec3 cross(Vec3 v) {
        return new Vec3(y * v.z - z * v.y, z * v.x - x * v.z, x * v.y - y * v.x);
    }

    // Called on a unit direction. The cross product fixes the plane of the turn.
    Vec3 turnTowards(Vec3 offset, double degrees) {
        if (offset.length() == 0) return this;
        Vec3 goal = offset.normalize();
        Vec3 normal = cross(goal);
        double limit = Math.toRadians(degrees);
        if (Math.atan2(normal.length(), dot(goal)) <= limit) return goal;
        if (normal.length() == 0) {
            // Exactly opposite headings have no unique turn plane.
            normal = cross(Math.abs(y) < 0.9 ? new Vec3(0, 1, 0) : new Vec3(1, 0, 0));
        }
        Vec3 tangent = normal.normalize().cross(this);
        return multiply(Math.cos(limit)).add(tangent.multiply(Math.sin(limit))).normalize();
    }
}
