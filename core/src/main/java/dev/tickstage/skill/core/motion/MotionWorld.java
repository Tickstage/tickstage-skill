package dev.tickstage.skill.core.motion;

import dev.tickstage.skill.core.projectile.Vec3;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

public interface MotionWorld {
    record Frame(UUID world, Vec3 caster, Vec3 target, double clearance) {
        public Frame {
            Objects.requireNonNull(world);
            Objects.requireNonNull(caster);
            Objects.requireNonNull(target);
            if (!Double.isFinite(clearance) || clearance < 0) throw new IllegalArgumentException("Invalid clearance");
        }
    }

    MotionWorld NONE = new MotionWorld() {
        @Override public Optional<Frame> frame(UUID caster, UUID target, MotionSpec.Kind kind) {
            return Optional.empty();
        }
        @Override public boolean move(UUID mover, UUID world, Vec3 delta) { return false; }
    };

    Optional<Frame> frame(UUID caster, UUID target, MotionSpec.Kind kind);

    default Optional<Frame> mobPlayerFrame(UUID caster, UUID target) { return Optional.empty(); }

    default Optional<UUID> dashWorld(UUID actor) { return Optional.empty(); }

    boolean move(UUID mover, UUID world, Vec3 delta);

    default void onMotionError(UUID caster, RuntimeException error) {
        System.getLogger(MotionWorld.class.getName()).log(System.Logger.Level.WARNING, "Motion failed for " + caster, error);
    }
}
