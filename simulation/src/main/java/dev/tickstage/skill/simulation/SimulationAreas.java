package dev.tickstage.skill.simulation;

import dev.tickstage.skill.core.geometry.AreaQuery;
import dev.tickstage.skill.core.geometry.AreaTarget;
import dev.tickstage.skill.core.projectile.Vec3;

import java.util.List;
import java.util.UUID;

public final class SimulationAreas implements AreaQuery {
    private final SkillSimulation simulation;

    public SimulationAreas(SkillSimulation simulation) {
        this.simulation = simulation;
    }

    @Override
    public boolean allied(UUID caster, UUID target) {
        return simulation.active(caster) && simulation.active(target) && !simulation.enemies(caster, target);
    }

    @Override
    public List<UUID> select(Search s) {
        var caster = s.caster();
        if (!simulation.active(caster) || s.point() != null && !simulation.pointActive(caster, s.point())) return List.of();
        boolean players = s.target() == AreaTarget.MOB_PLAYERS;
        var role = simulation.role(caster);
        if (players && role != SkillSimulation.Role.UNSPECIFIED && role != SkillSimulation.Role.MONSTER) return List.of();
        Vec3 origin, direction;
        if (s.point() != null) {
            origin = s.point().position();
            direction = new Vec3(0, 0, 1);
        } else if (s.aim() != null) {
            origin = s.aim().origin();
            direction = s.aim().direction();
        } else {
            if (!simulation.active(s.center()) || !simulation.active(s.primary())) return List.of();
            origin = simulation.point(s.center());
            direction = simulation.point(s.primary()).subtract(simulation.point(caster));
        }
        simulation.skipped(s,origin,direction);
        var sightOrigin = s.point() == null ? origin : s.point().above();
        var nearest = new Nearest(origin, direction, s.shape(), s.limit(), s.sight() && simulation.projectileWorld().hasObstacles()
                ? (from, to) -> simulation.projectileWorld().clearLine(sightOrigin, to) : null, s.sort());
        var bounds = s.shape().bounds(origin, direction);
        simulation.visitActors(caster, bounds.min(), bounds.max(), 0, !s.target().hostile(), s.target() == AreaTarget.PARTY, (id, pos) -> {
            if (players && simulation.role(id) != SkillSimulation.Role.UNSPECIFIED && simulation.role(id) != SkillSimulation.Role.PLAYER) return;
            if (!s.shape().contains(origin, direction, pos) || !s.filter().test(id)) return;
            nearest.offer(id, pos, s.sort() == Sort.LOWEST_HEALTH ? simulation.health(id) / simulation.attribute(id, "max_health") : 0);
        });
        return nearest.result();
    }
}
