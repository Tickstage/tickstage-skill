package dev.tickstage.skill.core.projectile;

import java.util.OptionalDouble;

public record Aabb(Vec3 min, Vec3 max) {
    public Aabb {
        if (min.x() > max.x() || min.y() > max.y() || min.z() > max.z())
            throw new IllegalArgumentException("Inverted bounds");
    }

    public Aabb expand(double radius) {
        if (radius < 0) throw new IllegalArgumentException("Negative radius");
        var delta = new Vec3(radius, radius, radius);
        return new Aabb(min.subtract(delta), max.add(delta));
    }

    /** First contact fraction on the closed segment. Starting inside counts as zero. */
    public OptionalDouble intersect(Vec3 from, Vec3 to) {
        double enter = 0, exit = 1;
        for (int axis = 0; axis < 3; axis++) {
            double start = component(from, axis);
            double delta = component(to, axis) - start;
            double low = component(min, axis), high = component(max, axis);
            if (delta == 0) {
                if (start < low || start > high) return OptionalDouble.empty();
                continue;
            }
            double a = (low - start) / delta;
            double b = (high - start) / delta;
            enter = Math.max(enter, Math.min(a, b));
            exit = Math.min(exit, Math.max(a, b));
            if (enter > exit) return OptionalDouble.empty();
        }
        return OptionalDouble.of(enter);
    }

    private static double component(Vec3 v, int axis) {
        return axis == 0 ? v.x() : axis == 1 ? v.y() : v.z();
    }
}
