package dev.tickstage.skill.core.object.movement;

import dev.tickstage.skill.core.projectile.Vec3;
import java.util.Objects;

/** Per-object motion only. The caller traces the proposed segment and commits its actual endpoint. */
public final class FlightPath {
    private static final Vec3 FORWARD = new Vec3(0, 0, 1);
    private final MotionSpec spec;
    private final int slot, count, returnWindow;
    private final double sinSlot, cosSlot;
    private long formationStart = Long.MIN_VALUE;
    private Vec3 entryOffset;
    private int formationSlot, stageIndex;
    private Vec3 position, velocity = new Vec3(0, 0, 0);

    public FlightPath(MotionSpec spec, int slot, int count, Vec3 center) {
        this.spec = Objects.requireNonNull(spec);
        this.slot = slot;
        this.count = count;
        if (slot < 0 || slot >= count) throw new IllegalArgumentException("Invalid slot");
        double angle = spec.path().isEmpty() ? 0 : 2 * Math.PI * slot / count;
        sinSlot = angle == 0 ? 0 : StrictMath.sin(angle);
        cosSlot = angle == 0 ? 1 : StrictMath.cos(angle);
        double diameter = spec.path().isEmpty() ? 2 * spec.radius() : PathFrame.diameter(spec.path());
        returnWindow = (int) Math.ceil(diameter / spec.speed()) + 1;
        position = anchor(center, 0, FORWARD);
    }

    /** Resolve the spawn heading before the host clips the initial segment against terrain. */
    public void place(Vec3 center, Vec3 forward) {
        position = anchor(center, 0, forward);
        velocity = new Vec3(0, 0, 0);
    }

    public Vec3 position() { return position; }
    public Vec3 velocity() { return velocity; }

    /** Rotate along the shortest spherical arc. Preserve the previous axis at zero distance. */
    public Vec3 facing(Vec3 current, Vec3 goal) {
        if (goal.length() < 1e-9) return current.length() < 1e-9 ? FORWARD : current.normalize();
        if (current.length() < 1e-9) return goal.normalize();
        return ObjectMotion.seek(new Vec3(0, 0, 0), current, goal.normalize(), 1, spec.turn()).normalize();
    }

    public Vec3 next(String state, Vec3 center, Vec3 target, long age, long stateAge) {
        return next(state, center, target, age, stateAge, FORWARD);
    }

    public Vec3 next(String state, Vec3 center, Vec3 target, long age, long stateAge, Vec3 forward) {
        if (age < 0 || stateAge < 1) throw new IllegalArgumentException("Invalid flight age");
        return switch (state) {
            case "orbit" -> ObjectMotion.recall(position, anchor(center, age, forward), spec.speed());
            case "formation" -> formation(center, forward, age, stateAge);
            case "seek" -> {
                double speed = spec.acceleration() == 0 ? spec.speed()
                        : Math.min(spec.speed(), stateAge * spec.acceleration());
                yield ObjectMotion.seek(position, velocity, target, speed,
                        stateAge == 1 || target.subtract(position).length() <= 2 * speed ? 180 : spec.turn());
            }
            case "return" -> intercept(center, age, stateAge, forward);
            default -> throw new IllegalArgumentException("Unknown flight state " + state);
        };
    }

    private Vec3 formation(Vec3 center, Vec3 forward, long age, long stateAge) {
        var layout = spec.formation();
        if (layout == null)
            return ObjectMotion.recall(position, ObjectMotion.formation(center, forward, slot, count,
                    2 * spec.radius() / Math.max(1, count - 1), spec.height()), spec.speed());
        long entered = age - stateAge;
        if (formationStart != entered) {
            formationStart = entered;
            stageIndex = 0;
            entryOffset = position.subtract(center);
            formationSlot = spec.path().isEmpty()
                    ? layout.assign(slot, count, (entered * spec.spin()) % 360, forward) : slot;
        }
        // Tick N can finish one transition and be the origin of the next. Always ease
        // from the last committed (possibly terrain-clipped) point, never an ideal slot.
        var stages = spec.stages();
        while (stageIndex < stages.size() && stateAge > stages.get(stageIndex).tick()) {
            entryOffset = position.subtract(center);
            var previous = stageIndex == 0 ? layout : stages.get(stageIndex - 1).formation();
            formationSlot = previous.reassign(formationSlot, count, stages.get(stageIndex).formation());
            stageIndex++;
        }
        if (stageIndex > 0) {
            var stage = stages.get(stageIndex - 1);
            layout = stage.formation();
            stateAge -= stage.tick();
        }
        var goal = layout.destination(center, forward, formationSlot, count);
        if (stateAge < layout.duration()) {
            double t = (double) stateAge / layout.duration();
            double u = t * t * (3 - 2 * t);
            Vec3 start = center.add(entryOffset);
            goal = start.add(goal.subtract(start).multiply(u));
        }
        return ObjectMotion.recall(position, goal, spec.speed());
    }

    public void commit(Vec3 actual) {
        velocity = actual.subtract(position);
        position = actual;
    }

    public boolean arrived(Vec3 center, long age) {
        return arrived(center, age, FORWARD);
    }

    public boolean arrived(Vec3 center, long age, Vec3 forward) {
        return position.equals(anchor(center, age, forward));
    }

    public double homeRadius(long age) {
        return spec.path().isEmpty() ? Math.hypot(spec.radius(), spec.height()) : PathFrame.sample(spec.path(), age).length();
    }

    private Vec3 anchor(Vec3 center, long age, Vec3 forward) {
        if (spec.path().isEmpty())
            return ObjectMotion.orbit(center, slot, count, age, spec.radius(), spec.height(), spec.spin());
        var offset = PathFrame.sample(spec.path(), age);
        double horizontal = Math.hypot(forward.x(), forward.z());
        double fx = horizontal == 0 ? 0 : forward.x() / horizontal;
        double fz = horizontal == 0 ? 1 : forward.z() / horizontal;
        // Replicate the same local path at equally spaced headings around the owner.
        double x = fx * cosSlot - fz * sinSlot;
        double z = fz * cosSlot + fx * sinSlot;
        return new Vec3(center.x() + x * offset.z() - z * offset.x(), center.y() + offset.y(),
                center.z() + z * offset.z() + x * offset.x());
    }

    private Vec3 intercept(Vec3 center, long age, long stateAge, Vec3 forward) {
        Vec3 current = anchor(center, age, forward);
        if (current.subtract(position).length() <= spec.speed()) return current;
        // A fast orbit may outrun direct pursuit. Aim at one fixed future phase per window.
        // A whole window covers the full curve diameter even at minimum speed.
        int left = returnWindow - (int) ((stateAge - 1) % returnWindow);
        Vec3 future = anchor(center, age + left - 1, forward);
        double distance = future.subtract(position).length();
        return ObjectMotion.recall(position, future, Math.min(spec.speed(), distance / left));
    }
}
