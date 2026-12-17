package dev.tickstage.skill.simulation;

import dev.tickstage.skill.core.geometry.AreaQuery;
import dev.tickstage.skill.core.geometry.GroundPoint;
import dev.tickstage.skill.core.geometry.AreaShape;
import dev.tickstage.skill.core.geometry.AreaTarget;
import dev.tickstage.skill.core.projectile.Aim;
import dev.tickstage.skill.core.projectile.Vec3;

import java.util.List;
import java.util.UUID;

public final class SimulationAreas implements AreaQuery {
    private final SkillSimulation simulation;

    public SimulationAreas(SkillSimulation simulation) {
        this.simulation = simulation;
    }

    @Override
    public List<UUID> enemies(UUID caster, UUID center, UUID aim, AreaShape shape, int limit, boolean sight) {
        return select(caster, center, aim, shape, limit, sight, false, false);
    }

    @Override
    public boolean allied(UUID caster, UUID target) {
        return simulation.active(caster) && simulation.active(target) && !simulation.enemies(caster, target);
    }

    @Override
    public List<UUID> allies(UUID caster, UUID center, UUID aim, AreaShape shape, int limit,
                             boolean sight, boolean includeSelf) {
        return select(caster, center, aim, shape, limit, sight, true, includeSelf);
    }

    private List<UUID> select(UUID caster, UUID center, UUID aim, AreaShape shape, int limit,
                              boolean sight, boolean allies, boolean includeSelf) {
        if (!simulation.active(caster) || !simulation.active(center) || !simulation.active(aim)) return List.of();
        Vec3 direction = simulation.point(aim).subtract(simulation.point(caster));
        return select(caster, simulation.point(center), direction, shape, limit, sight, allies, includeSelf);
    }

    @Override
    public List<UUID> aimed(UUID caster, Aim aim, AreaShape shape, int limit, boolean sight, AreaTarget target) {
        if (!simulation.active(caster)) return List.of();
        return select(caster, aim.origin(), aim.direction(), shape, limit, sight,
                target != AreaTarget.ENEMIES, target == AreaTarget.PARTY);
    }

    @Override
    public List<UUID> atPoint(UUID caster, GroundPoint point, AreaShape shape, int limit, boolean sight, AreaTarget target) {
        if (!simulation.pointActive(caster, point)) return List.of();
        return select(caster, point.position(), new Vec3(0, 0, 1), shape, limit, sight,
                target != AreaTarget.ENEMIES, target == AreaTarget.PARTY, point.above());
    }

    private List<UUID> select(UUID caster, Vec3 origin, Vec3 direction, AreaShape shape, int limit,
                              boolean sight, boolean allies, boolean includeSelf) {
        return select(caster, origin, direction, shape, limit, sight, allies, includeSelf, origin);
    }

    private List<UUID> select(UUID caster, Vec3 origin, Vec3 direction, AreaShape shape, int limit,
                              boolean sight, boolean allies, boolean includeSelf, Vec3 sightOrigin) {
        var nearest = new Nearest(origin, direction, shape, limit, sight && simulation.projectileWorld().hasObstacles()
                ? (from, to) -> simulation.projectileWorld().clearLine(sightOrigin, to) : null);
        var bounds = shape.bounds(origin, direction);
        simulation.visitActors(caster, bounds.min(), bounds.max(), 0, allies, includeSelf, nearest::offer);
        return nearest.result();
    }
}
