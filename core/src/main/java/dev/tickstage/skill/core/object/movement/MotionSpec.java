package dev.tickstage.skill.core.object.movement;

import java.util.List;

/** Speed is measured in blocks per tick, spin in degrees per tick, stagger in ticks per slot. */
public record MotionSpec(double radius, double height, double spin, double speed, double range,
                         double collision, double damage, int stagger, List<PathFrame> path) {
    public MotionSpec(double radius, double height, double spin, double speed, double range,
                      double collision, double damage, int stagger) {
        this(radius, height, spin, speed, range, collision, damage, stagger, List.of());
    }

    public MotionSpec {
        path = List.copyOf(path);
        PathFrame.validate(path);
        check("radius", radius, .1, 12);
        check("height", height, -8, 8);
        check("spin", spin, -90, 90);
        check("speed", speed, .05, 4);
        check("range", range, 1, 48);
        check("collision", collision, 0, 1);
        check("damage", damage, 0, 10000);
        check("stagger", stagger, 0, 20);
    }

    private static void check(String name, double value, double min, double max) {
        if (!(value >= min && value <= max))
            throw new IllegalArgumentException(name + " must be in [" + min + "," + max + "]");
    }
}
