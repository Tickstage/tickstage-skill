package dev.tickstage.skill.simulation;

import dev.tickstage.skill.core.motion.MotionSpec;
import dev.tickstage.skill.core.motion.MotionWorld;
import dev.tickstage.skill.core.projectile.Vec3;

import java.util.Optional;
import java.util.UUID;

public final class SimulationMotion implements MotionWorld {
    private static final UUID WORLD = new UUID(0, 0);
    private final SkillSimulation simulation;
    private final double clearance;
    private long steps;
    private double distance;

    public long steps() { return steps; }
    public double distance() { return distance; }

    public SimulationMotion(SkillSimulation simulation) {
        this(simulation, 0.6);
    }

    public SimulationMotion(SkillSimulation simulation, double clearance) {
        if (!Double.isFinite(clearance) || clearance < 0) throw new IllegalArgumentException("Invalid clearance");
        this.simulation = simulation;
        this.clearance = clearance;
    }

    @Override
    public Optional<UUID> dashWorld(UUID actor) {
        return simulation.active(actor) ? Optional.of(WORLD) : Optional.empty();
    }

    @Override
    public Optional<Frame> frame(UUID caster, UUID target, MotionSpec.Kind kind) {
        if (kind != MotionSpec.Kind.DASH && simulation.active(target)
                && simulation.role(target) == SkillSimulation.Role.PLAYER) return Optional.empty();
        return pair(caster, target);
    }

    @Override
    public Optional<Frame> mobPlayerFrame(UUID caster, UUID target) {
        if (!simulation.active(caster) || !simulation.active(target)) return Optional.empty();
        var source = simulation.role(caster);
        var victim = simulation.role(target);
        if ((source != SkillSimulation.Role.MONSTER && source != SkillSimulation.Role.UNSPECIFIED)
                || (victim != SkillSimulation.Role.PLAYER && victim != SkillSimulation.Role.UNSPECIFIED)) return Optional.empty();
        return pair(caster, target);
    }

    private Optional<Frame> pair(UUID caster, UUID target) {
        if (!simulation.enemies(caster, target)) return Optional.empty();
        return Optional.of(new Frame(WORLD, simulation.point(caster), simulation.point(target), clearance));
    }

    @Override
    public boolean move(UUID mover, UUID world, Vec3 delta) {
        if (!WORLD.equals(world) || !simulation.active(mover)) return false;
        var from = simulation.point(mover);
        var to = from.add(delta);
        if (!simulation.projectileWorld().clearMotion(mover, from, to)) return false;
        simulation.move(mover, to.x(), to.y(), to.z());
        steps++;
        distance += to.subtract(from).length();
        return true;
    }

    @Override
    public void onMotionError(UUID caster, RuntimeException error) {
        simulation.onError(caster, "motion", error);
    }
}
