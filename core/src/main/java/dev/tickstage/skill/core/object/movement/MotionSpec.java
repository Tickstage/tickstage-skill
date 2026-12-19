package dev.tickstage.skill.core.object.movement;

import java.util.List;

/** Speed is measured in blocks per tick, spin in degrees per tick, stagger in ticks per slot. */
public record MotionSpec(double radius, double height, double spin, double speed, double range,
                         double collision, double damage, int stagger, List<PathFrame> path,
                         FormationSpec formation, int aimTicks, double acceleration, double turn, double tip,
                         List<FormationStage> stages) {
    public MotionSpec(double radius, double height, double spin, double speed, double range,
                      double collision, double damage, int stagger, List<PathFrame> path,
                      FormationSpec formation, int aimTicks, double acceleration, double turn, double tip) {
        this(radius, height, spin, speed, range, collision, damage, stagger, path, formation,
                aimTicks, acceleration, turn, tip, List.of());
    }

    public MotionSpec(double radius, double height, double spin, double speed, double range,
                      double collision, double damage, int stagger, List<PathFrame> path) {
        this(radius, height, spin, speed, range, collision, damage, stagger, path, null, 0, 0, 30, 0);
    }

    public MotionSpec(double radius, double height, double spin, double speed, double range,
                      double collision, double damage, int stagger) {
        this(radius, height, spin, speed, range, collision, damage, stagger, List.of());
    }

    public MotionSpec {
        path = List.copyOf(path);
        PathFrame.validate(path);
        stages = List.copyOf(stages);
        if (!stages.isEmpty()) {
            if (formation == null || stages.size() > 8)
                throw new IllegalArgumentException("Expected a base formation and at most 8 stages");
            int ready = formation.duration();
            for (var stage : stages) {
                if (stage.tick() < ready)
                    throw new IllegalArgumentException("Formation stages must not overlap; earliest next tick " + ready);
                ready = stage.tick() + stage.formation().duration();
            }
        }
        if (aimTicks < 0 || aimTicks > 40) throw new IllegalArgumentException("Expected aimTicks in [0,40]");
        check("acceleration", acceleration, 0, 4);
        check("turn", turn, 1, 180);
        check("tip", tip, 0, 2);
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
