package dev.tickstage.skill.simulation;

import dev.tickstage.skill.core.projectile.Vec3;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.function.Consumer;

/** Horizontal broad phase for point actors. Exact 3D tests remain with each query. */
final class SpatialIndex<T> {
    private static final int CELL_SIZE = 4;
    private static final int MAX_PROBES = 256;
    // Cover rounding at any representable cell edge. Larger coordinates share the edge cells.
    private static final double PADDING = 4 * Math.ulp((double) Integer.MIN_VALUE * CELL_SIZE);
    private record Cell(int x, int z) {
        static Cell of(Vec3 point) {
            return new Cell(cell(point.x()), cell(point.z()));
        }
    }

    private final Map<Cell, LinkedHashSet<T>> cells = new HashMap<>();

    private static int cell(double coordinate) {
        // Saturating conversion groups extreme coordinates in the edge cells.
        return (int) Math.floor(coordinate / CELL_SIZE);
    }

    void add(T actor, Vec3 point) {
        cells.computeIfAbsent(Cell.of(point), key -> new LinkedHashSet<>()).add(actor);
    }

    void remove(T actor, Vec3 point) {
        var key = Cell.of(point);
        var bucket = cells.get(key);
        bucket.remove(actor);
        if (bucket.isEmpty()) cells.remove(key);
    }

    void move(T actor, Vec3 from, Vec3 to) {
        if (Cell.of(from).equals(Cell.of(to))) return;
        remove(actor, from);
        add(actor, to);
    }

    /** Return false before visiting any actor if a full scan is cheaper or safer. */
    boolean visit(Vec3 from, Vec3 to, double radius, Consumer<T> visitor) {
        double pad = radius + PADDING;
        long x0 = cell(Math.min(from.x(), to.x()) - pad), x1 = cell(Math.max(from.x(), to.x()) + pad);
        long z0 = cell(Math.min(from.z(), to.z()) - pad), z1 = cell(Math.max(from.z(), to.z()) + pad);
        // Each span may be 2^32. Divide before multiplying and iterate with longs.
        if (x1 - x0 + 1 > MAX_PROBES / (z1 - z0 + 1)) return false;
        for (long x = x0; x <= x1; x++) {
            for (long z = z0; z <= z1; z++) {
                var bucket = cells.get(new Cell((int) x, (int) z));
                if (bucket != null) bucket.forEach(visitor);
            }
        }
        return true;
    }
}
