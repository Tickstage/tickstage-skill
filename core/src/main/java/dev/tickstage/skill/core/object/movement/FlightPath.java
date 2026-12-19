package dev.tickstage.skill.core.object.movement;

import dev.tickstage.skill.core.projectile.Vec3;
import java.util.Objects;

/** Per-object motion only. The caller traces the proposed segment and commits its actual endpoint. */
public final class FlightPath {
    private static final Vec3 FORWARD = new Vec3(0, 0, 1);
    private final MotionSpec spec;
    private final int slot, count;
    private Vec3 position, velocity = new Vec3(0, 0, 0);

    public FlightPath(MotionSpec spec, int slot, int count, Vec3 center) {
        this.spec = Objects.requireNonNull(spec);
        this.slot = slot;
        this.count = count;
        position = anchor(center, 0);
    }

    public Vec3 position() { return position; }

    public Vec3 next(String state, Vec3 center, Vec3 target, long age, long stateAge) {
        return next(state, center, target, age, stateAge, FORWARD);
    }

    public Vec3 next(String state, Vec3 center, Vec3 target, long age, long stateAge, Vec3 forward) {
        if (age < 0 || stateAge < 1) throw new IllegalArgumentException("Invalid flight age");
        return switch (state) {
            case "orbit" -> ObjectMotion.recall(position, anchor(center, age), spec.speed());
            case "formation" -> ObjectMotion.recall(position,
                    ObjectMotion.formation(center, forward, slot, count,
                            2 * spec.radius() / Math.max(1, count - 1), spec.height()), spec.speed());
            case "seek" -> ObjectMotion.seek(position, velocity, target, spec.speed(),
                    stateAge == 1 || target.subtract(position).length() <= 2 * spec.speed() ? 180 : 45);
            case "return" -> intercept(center, age, stateAge);
            default -> throw new IllegalArgumentException("Unknown flight state " + state);
        };
    }

    public void commit(Vec3 actual) {
        velocity = actual.subtract(position);
        position = actual;
    }

    public boolean arrived(Vec3 center, long age) {
        return position.equals(anchor(center, age));
    }

    private Vec3 anchor(Vec3 center, long age) {
        return ObjectMotion.orbit(center, slot, count, age, spec.radius(), spec.height(), spec.spin());
    }

    private Vec3 intercept(Vec3 center, long age, long stateAge) {
        Vec3 current = anchor(center, age);
        if (current.subtract(position).length() <= spec.speed()) return current;
        // A fast orbit may outrun direct pursuit. Aim at one fixed future phase per window.
        // After approaching the ring, a whole window covers its diameter even at minimum speed.
        int window = (int) Math.ceil(2 * spec.radius() / spec.speed()) + 1;
        int left = window - (int) ((stateAge - 1) % window);
        Vec3 future = anchor(center, age + left - 1);
        double distance = future.subtract(position).length();
        return ObjectMotion.recall(position, future, Math.min(spec.speed(), distance / left));
    }
}
