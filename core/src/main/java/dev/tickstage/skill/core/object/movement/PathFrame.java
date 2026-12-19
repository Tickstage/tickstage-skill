package dev.tickstage.skill.core.object.movement;

import dev.tickstage.skill.core.projectile.Vec3;
import java.util.List;
import java.util.Objects;

/**
 * The endpoint describes its incoming segment. Coordinates and both optional control points
 * are absolute offsets from the current anchor in the right / up / horizontal-forward basis.
 */
public record PathFrame(int tick, Vec3 local, String easing, Vec3 c1, Vec3 c2) {
    public PathFrame {
        if (tick < 0 || tick > 72000) throw new IllegalArgumentException("Path tick must be in [0,72000]");
        check(local);
        if ((c1 == null) != (c2 == null)) throw new IllegalArgumentException("Path requires both c1 and c2");
        if (c1 != null) {
            check(c1);
            check(c2);
        }
        switch (easing) {
            case "linear", "easeIn", "easeOut", "easeInOut" -> {}
            default -> throw new IllegalArgumentException("Unknown path easing " + easing);
        }
        if (tick == 0 && (c1 != null || !easing.equals("linear")))
            throw new IllegalArgumentException("The first path frame has no incoming segment");
    }

    private static void check(Vec3 offset) {
        Objects.requireNonNull(offset);
        if (Math.abs(offset.x()) > 12 || Math.abs(offset.y()) > 12 || Math.abs(offset.z()) > 12)
            throw new IllegalArgumentException("Each local path component must be in [-12,12]");
    }

    static void validate(List<PathFrame> frames) {
        if (frames.isEmpty()) return;
        if (frames.size() < 2 || frames.size() > 64 || frames.getFirst().tick != 0)
            throw new IllegalArgumentException("Expected 2..64 path frames starting at tick 0");
        for (int i = 1; i < frames.size(); i++)
            if (frames.get(i).tick <= frames.get(i - 1).tick)
                throw new IllegalArgumentException("Path ticks must strictly increase");
    }

    /** Sample a validated MotionSpec at an absolute age; no accumulated phase or mutable cursor. */
    static Vec3 sample(List<PathFrame> frames, long age) {
        var first = frames.getFirst();
        var last = frames.getLast();
        if (age >= last.tick) {
            // Treat -0.0 and +0.0 as the same authored coordinate.
            if (first.local.x() != last.local.x() || first.local.y() != last.local.y()
                    || first.local.z() != last.local.z()) return last.local;
            age %= last.tick;
        }
        int lo = 0, hi = frames.size() - 1;
        while (hi - lo > 1) {
            int mid = (lo + hi) >>> 1;
            if (age < frames.get(mid).tick) hi = mid;
            else lo = mid;
        }
        var start = frames.get(lo);
        if (age == start.tick) return start.local;
        var end = frames.get(hi);
        double t = (double) (age - start.tick) / (end.tick - start.tick);
        double u = switch (end.easing) {
            case "easeIn" -> t * t;
            case "easeOut" -> t * (2 - t);
            case "easeInOut" -> t * t * (3 - 2 * t);
            default -> t;
        };
        return end.c1 == null
                ? start.local.add(end.local.subtract(start.local).multiply(u))
                : ObjectMotion.bezier(start.local, end.c1, end.c2, end.local, u);
    }

    /** Control polygon contains the entire curve. Its diameter bounds interception time. */
    static double diameter(List<PathFrame> frames) {
        double minX = 12, maxX = -12, minY = 12, maxY = -12, minZ = 12, maxZ = -12;
        for (var frame : frames) {
            for (var p : new Vec3[]{frame.local, frame.c1, frame.c2}) {
                if (p == null) continue;
                minX = Math.min(minX, p.x());
                maxX = Math.max(maxX, p.x());
                minY = Math.min(minY, p.y());
                maxY = Math.max(maxY, p.y());
                minZ = Math.min(minZ, p.z());
                maxZ = Math.max(maxZ, p.z());
            }
        }
        return Math.hypot(Math.hypot(maxX - minX, maxZ - minZ), maxY - minY);
    }
}
