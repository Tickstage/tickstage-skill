package dev.tickstage.skill.core.object.movement;

import dev.tickstage.skill.core.projectile.Vec3;
import java.util.Arrays;

/** Owner-relative rows. A positive arc pulls the outer columns back from the center. */
public record FormationSpec(int columns, double spacing, double rowHeight, double height,
                            double forward, double arc, int duration) {
    public FormationSpec {
        if (columns < 1 || columns > 64 || duration < 1 || duration > 80)
            throw new IllegalArgumentException("Expected columns in [1,64] and duration in [1,80]");
        if (!(spacing >= .3 && spacing <= 3 && rowHeight >= .3 && rowHeight <= 3))
            throw new IllegalArgumentException("Expected spacing and rowHeight in [.3,3]");
        if (!(height >= -6 && height <= 8 && Math.abs(forward) <= 6 && Math.abs(arc) <= 6))
            throw new IllegalArgumentException("Formation height must be in [-6,8], forward and arc in [-6,6]");
    }

    /** Rotate the assignment once at entry. Keep the leading arc across the front row and
     * reverse the back arc, so both halves of the ring fan out instead of crossing at center. */
    int assign(int slot, int count, double ringDegrees, Vec3 heading) {
        double yaw = Math.hypot(heading.x(), heading.z()) < 1e-8
                ? Math.PI / 2 : StrictMath.atan2(heading.z(), heading.x());
        double relativeSlot = (ringDegrees / 360 - yaw / (2 * Math.PI)) * count;
        int start = (int) Math.round(-relativeSlot - .5 * (Math.min(columns, count) - 1));
        return Math.floorMod(slot - start, count);
    }

    // The ring fans out in alternating directions. Keep left-to-right order when
    // changing row widths so the reversed row does not fold through its midpoint.
    int reassign(int index, int count, FormationSpec next) {
        if (columns == next.columns) return index;
        double side = side(index, count);
        int rank = 0;
        var order = new long[count];
        for (int i = 0; i < count; i++) {
            double other = side(i, count);
            if (other < side || (other == side && i < index)) rank++;
            // Side offsets are exact quarter slots; use the original index to break ties.
            order[i] = ((long) (next.side(i, count) * 4) << 32) | i;
        }
        Arrays.sort(order);
        return (int) order[rank];
    }

    private double side(int index, int count) {
        int row = index / columns;
        int width = Math.min(columns, count - row * columns);
        double column = index % columns - (width - 1) * .5;
        if ((row & 1) != 0) column = -column;
        // Stagger complete adjacent rows by half a slot. A partial row remains centered.
        double stagger = count > columns && width == columns && width > 1
                ? ((row & 1) == 0 ? -.25 : .25) : 0;
        return column + stagger;
    }

    Vec3 destination(Vec3 center, Vec3 heading, int index, int count) {
        int row = index / columns;
        int width = Math.min(columns, count - row * columns);
        double column = index % columns - (width - 1) * .5;
        if ((row & 1) != 0) column = -column;
        double edge = width == 1 ? 0 : 2 * column / (width - 1);
        double ahead = forward - arc * edge * edge;
        double side = spacing * side(index, count);
        double h = Math.hypot(heading.x(), heading.z());
        double x = h < 1e-8 ? 0 : heading.x() / h;
        double z = h < 1e-8 ? 1 : heading.z() / h;
        return new Vec3(center.x() + x * ahead - z * side, center.y() + height + row * rowHeight,
                center.z() + z * ahead + x * side);
    }
}
