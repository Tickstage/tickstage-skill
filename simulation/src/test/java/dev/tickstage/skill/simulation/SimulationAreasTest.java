package dev.tickstage.skill.simulation;

import dev.tickstage.skill.core.geometry.AreaShape;
import dev.tickstage.skill.core.projectile.Aabb;
import dev.tickstage.skill.core.projectile.Vec3;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SimulationAreasTest {
    private final SkillSimulation sim = new SkillSimulation();
    private final SimulationAreas areas = new SimulationAreas(sim);
    private final UUID caster = sim.spawn("red", 20, 0, 0, 0);
    private final UUID aim = sim.spawn("blue", 20, 4, 0, 0);

    @Test
    void centeredSectorKeepsCasterHeadingAndExcludesAlliesAndMissingActors() {
        sim.spawn("red", 20, 5, 0, 0);
        sim.spawn("blue", 20, 3, 0, 0);
        UUID first = sim.spawn("blue", 20, 6, 0, 1);
        UUID second = sim.spawn("blue", 20, 6, 0, -1);
        var sector = new AreaShape.Sector(4, 2, 90);
        assertEquals(List.of(aim, first, second), areas.enemies(caster, aim, aim, sector, 64, false));
        sim.remove(first);
        assertEquals(List.of(aim, second), areas.enemies(caster, aim, aim, sector, 2, false));
        sim.remove(aim);
        assertTrue(areas.enemies(caster, caster, aim, sector, 2, false).isEmpty());
    }

    @Test
    void optionalVisibilityStartsAtTheChosenCenterAndDoesNotSpendSlotsOnOccludedActors() {
        UUID beyond = sim.spawn("blue", 20, 6, 0, 0);
        UUID visible = sim.spawn("blue", 20, 0, 0, 7);
        var sphere = new AreaShape.Sphere(8);
        sim.projectileWorld().addObstacle(new Aabb(new Vec3(1, -1, -1), new Vec3(2, 1, 1)));
        assertEquals(List.of(visible), areas.enemies(caster, caster, aim, sphere, 1, true));
        assertEquals(List.of(aim), areas.enemies(caster, caster, aim, sphere, 1, false));
        assertEquals(List.of(aim, beyond), areas.enemies(caster, aim, aim, sphere, 2, true));
    }
}
