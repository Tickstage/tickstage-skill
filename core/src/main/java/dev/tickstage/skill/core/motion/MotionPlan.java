package dev.tickstage.skill.core.motion;

import dev.tickstage.skill.core.projectile.Vec3;

import java.util.Optional;

import static dev.tickstage.skill.core.motion.MotionSpec.Kind.*;

/** Fixed horizontal heading. Targeted pull and dash stop at the other actor. */
record MotionPlan(MotionSpec spec, Vec3 heading, double distance) {
    /** Near-vertical aim has no stable horizontal heading. */
    static Vec3 dashHeading(Vec3 direction) {
        if (direction == null) return null;
        double length = Math.hypot(direction.x(), direction.z());
        if (length <= 1e-8 || !Double.isFinite(length)) return null;
        return new Vec3(direction.x() / length, 0, direction.z() / length);
    }

    static Optional<MotionPlan> create(MotionSpec spec, MotionWorld.Frame frame) {
        Vec3 delta = toward(frame, spec.kind());
        double length = delta.length();
        double distance = spec.kind() == KNOCKBACK ? spec.distance() : Math.min(spec.distance(), length - frame.clearance());
        if (length == 0 || distance <= 0) return Optional.empty();
        return Optional.of(new MotionPlan(spec, delta.normalize(), distance));
    }

    private static Vec3 toward(MotionWorld.Frame frame, MotionSpec.Kind kind) {
        var delta = kind == PULL ? frame.caster().subtract(frame.target()) : frame.target().subtract(frame.caster());
        return new Vec3(delta.x(), 0, delta.z());
    }

    double gap(MotionWorld.Frame frame) {
        if (spec.kind() == KNOCKBACK) return Double.POSITIVE_INFINITY;
        return heading.dot(toward(frame, spec.kind())) - frame.clearance();
    }

    double step(int tick) {
        double duration = spec.durationTicks();
        var easing = spec.easing();
        return distance * (easing.progress(tick / duration) - easing.progress((tick - 1) / duration));
    }
}
