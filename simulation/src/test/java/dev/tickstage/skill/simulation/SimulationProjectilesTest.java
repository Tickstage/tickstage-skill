package dev.tickstage.skill.simulation;

import dev.tickstage.skill.core.projectile.Aabb;
import dev.tickstage.skill.core.projectile.Collision;
import dev.tickstage.skill.core.projectile.ProjectileEngine;
import dev.tickstage.skill.core.projectile.ProjectileSpec;
import dev.tickstage.skill.core.projectile.Vec3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SimulationProjectilesTest {
    private final SkillSimulation sim = new SkillSimulation();
    private final SimulationProjectiles world = sim.projectileWorld();
    private final UUID owner = sim.spawn("red", 20, 0, 0, 0);
    private final Vec3 from = new Vec3(0, 0, 0);
    private final Vec3 to = new Vec3(10, 0, 0);

    @Test
    void traceUsesCurrentPositionsAndBreaksTiesBySpawnOrder() {
        sim.spawn("red", 20, 1, 0, 0);
        UUID far = sim.spawn("blue", 20, 8, 0, 0);
        UUID first = sim.spawn("blue", 20, 3, 0, 0);
        UUID second = sim.spawn("blue", 20, 3, 0, 0);
        assertEquals(Collision.hit(0.3, first), world.trace(owner, from, to, 0, Set.of()).orElseThrow());
        assertEquals(Collision.hit(0.3, second), world.trace(owner, from, to, 0, Set.of(first)).orElseThrow());
        sim.remove(second);
        assertTrue(world.position(second).isEmpty());
        sim.move(first, 3, 0.5, 0);
        assertEquals(Collision.hit(0.8, far), world.trace(owner, from, to, 0, Set.of()).orElseThrow());
        assertEquals(Collision.hit(0.25, first), world.trace(owner, from, to, 0.5, Set.of()).orElseThrow());
    }

    @Test
    void obstaclesTakePriorityAtEqualDistanceIncludingRadius() {
        UUID enemy = sim.spawn("blue", 20, 4, 0, 0);
        world.addObstacle(new Aabb(new Vec3(8, -1, -1), to));
        world.addObstacle(new Aabb(new Vec3(4, -1, -1), new Vec3(5, 1, 1)));
        assertEquals(Collision.block(0.35), world.trace(owner, from, to, 0.5, Set.of()).orElseThrow());
        world.clearObstacles();
        assertEquals(Collision.hit(0.35, enemy), world.trace(owner, from, to, 0.5, Set.of()).orElseThrow());
    }

    @Test
    void fastFlightPiercesOnlyTargetsBeforeTheWallAndRecordsClippedSegments() {
        UUID first = sim.spawn("blue", 20, 2, 0, 0);
        sim.spawn("blue", 20, 9, 0, 0);
        Vec3 wall = new Vec3(6, 0, 0);
        world.addObstacle(new Aabb(wall, wall));
        var hits = new ArrayList<UUID>();
        var before = world.trails();
        try (var flights = new ProjectileEngine(world)) {
            flights.launch(owner, null, from, to, new ProjectileSpec(200, 32, 4, 0, 0, 2),
                    (caster, target) -> hits.add(target));
            sim.advance(1);
            flights.tick();
            assertEquals(0, flights.size());
        }
        assertTrue(before.isEmpty());
        assertEquals(List.of(first), hits);
        Vec3 point = new Vec3(2, 0, 0);
        assertEquals(List.of(new SimulationProjectiles.Trail(1, owner, from, point),
                new SimulationProjectiles.Trail(1, owner, point, wall)), world.trails());
    }
}
