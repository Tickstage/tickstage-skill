package dev.tickstage.skill.simulation;

import dev.tickstage.skill.core.geometry.AreaQuery;
import dev.tickstage.skill.core.geometry.AreaShape;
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
        if (!simulation.active(caster) || !simulation.active(center) || !simulation.active(aim)) return List.of();
        Vec3 direction = simulation.point(aim).subtract(simulation.point(caster));
        Vec3 origin = simulation.point(center);
        var nearest = new Nearest(origin, direction, shape, limit,
                sight && simulation.projectileWorld().hasObstacles() ? simulation.projectileWorld()::clearLine : null);
        var bounds = shape.bounds(origin, direction);
        simulation.visitEnemies(caster, bounds.min(), bounds.max(), 0, nearest::offer);
        return nearest.result();
    }
}
