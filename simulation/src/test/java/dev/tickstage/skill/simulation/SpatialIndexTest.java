package dev.tickstage.skill.simulation;

import dev.tickstage.skill.core.geometry.AreaTarget;
import dev.tickstage.skill.core.geometry.AreaQuery;
import dev.tickstage.skill.core.DamageRequest;
import dev.tickstage.skill.core.geometry.AreaShape;
import dev.tickstage.skill.core.projectile.Aabb;
import dev.tickstage.skill.core.projectile.Collision;
import dev.tickstage.skill.core.projectile.Vec3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class SpatialIndexTest {
    private final SkillSimulation sim = new SkillSimulation();
    private final UUID caster = sim.spawn("blue", 100, 0, 0, 0);
    private final List<UUID> actors = new ArrayList<>();
    private final List<Aabb> obstacles = List.of(
            new Aabb(new Vec3(-8, -2, -1), new Vec3(-7, 2, 1)),
            new Aabb(new Vec3(2, 0, 3), new Vec3(4, 3, 4)));

    private UUID spawn(double x, double y, double z) {
        UUID id = sim.spawn("red", 10, x, y, z);
        actors.add(id);
        return id;
    }

    private double squared(UUID id, Vec3 origin) {
        var delta = sim.point(id).subtract(origin);
        return delta.dot(delta);
    }

    private Comparator<UUID> order(Vec3 origin) {
        return Comparator.<UUID>comparingDouble(id -> squared(id, origin)).thenComparing(Comparator.naturalOrder());
    }

    private Optional<Collision> bruteTrace(Vec3 from, Vec3 to, double radius, Set<UUID> excluded) {
        Collision best = null;
        for (var obstacle : obstacles) {
            var time = obstacle.expand(radius).intersect(from, to);
            if (time.isPresent() && (best == null || time.getAsDouble() < best.fraction()))
                best = Collision.block(time.getAsDouble());
        }
        for (var id : actors) {
            if (excluded.contains(id) || !sim.enemies(caster, id)) continue;
            Vec3 point = sim.point(id);
            var time = new Aabb(point, point).expand(radius).intersect(from, to);
            if (time.isPresent() && (best == null || time.getAsDouble() < best.fraction()))
                best = Collision.hit(time.getAsDouble(), id);
        }
        return Optional.ofNullable(best);
    }

    @Test void seededQueriesMatchBruteForceDuringMovementAndRemoval() {
        var random = new Random(913744);
        obstacles.forEach(sim.projectileWorld()::addObstacle);
        for (int i = 0; i < 300; i++) {
            double x = random.nextInt(-32, 33), y = random.nextInt(-3, 4), z = random.nextInt(-32, 33);
            if (i % 7 == 0) actors.add(sim.spawn("blue", 10, x, y, z));
            else spawn(x, y, z);
        }
        var shapes = List.of(new AreaShape.Sphere(8), new AreaShape.Cylinder(12, 5),
                new AreaShape.Box(16, 4, 6), new AreaShape.Sector(12, 6, 130),
                new AreaShape.Cone(16, 4), new AreaShape.Capsule(15, 3));
        UUID aim = spawn(4, 0, 4);
        for (int i = 0; i < 240; i++) {
            UUID changed = actors.get(random.nextInt(300));
            if (i % 11 == 0) {
                sim.remove(changed);
                spawn(-4, 0, 8);
            } else if (sim.active(changed)) {
                sim.move(changed, random.nextDouble(-20, 20), 0, random.nextDouble(-20, 20));
            }
            sim.move(caster, random.nextInt(-16, 17), 0, random.nextInt(-16, 17));
            var from = sim.point(caster);
            var to = sim.point(aim);
            var direction = to.subtract(from);
            var shape = shapes.get(i % shapes.size());
            int limit = random.nextInt(1, 20);
            boolean sight = random.nextBoolean();
            var expected = actors.stream().filter(id -> sim.enemies(caster, id))
                    .filter(id -> shape.contains(from, direction, sim.point(id)))
                    .filter(id -> !sight || sim.projectileWorld().clearLine(from, sim.point(id)))
                    .sorted(order(from)).limit(limit).toList();
            assertEquals(expected, sim.areas().select(search(caster, caster, aim, shape, limit, sight, AreaTarget.ENEMIES)));
            double range = random.nextInt(0, 20);
            var excluded = Set.of(actors.get(random.nextInt(300)));
            var nearest = actors.stream().filter(id -> !excluded.contains(id) && sim.enemies(caster, id))
                    .filter(id -> squared(id, from) <= range * range)
                    .filter(id -> sim.projectileWorld().clearLine(from, sim.point(id))).min(order(from));
            assertEquals(nearest, sim.nearestEnemy(caster, caster, range, excluded));
            double radius = random.nextInt(0, 5) * .5;
            assertEquals(bruteTrace(from, to, radius, excluded),
                    sim.projectileWorld().trace(caster, from, to, radius, excluded));
        }
        sim.close();
    }

    @Test void exactCellEdgesUseUuidOrderAndRespectTerrainAndDeadActors() {
        for (int i = 0; i < 80; i++) spawn(100 + i, 0, 100);
        UUID first = spawn(4, 0, 0), second = spawn(-4, 0, 0);
        assertEquals(Optional.of(first), sim.nearestEnemy(caster, caster, 4, Set.of()));
        assertEquals(List.of(first, second), sim.areas().select(search(caster, caster, first, new AreaShape.Sphere(4), 2, false, AreaTarget.ENEMIES)));
        var from = sim.point(caster);
        var to = new Vec3(8, 0, 0);
        sim.move(second, 4, 0, 0);
        assertEquals(Optional.of(Collision.hit(.5, first)), sim.projectileWorld().trace(caster, from, to, 0, Set.of()));
        sim.projectileWorld().addObstacle(new Aabb(sim.point(first), sim.point(first)));
        assertEquals(Optional.of(Collision.block(.5)), sim.projectileWorld().trace(caster, from, to, 0, Set.of()));
        sim.damage(new DamageRequest(caster, first, "hit", 10, "physical"));
        assertTrue(sim.nearestEnemy(caster, caster, 4, Set.of()).isEmpty());
        sim.projectileWorld().clearObstacles();
        assertEquals(Optional.of(second), sim.nearestEnemy(caster, caster, 4, Set.of()));
        sim.remove(second);
        assertTrue(sim.nearestEnemy(caster, caster, 4, Set.of()).isEmpty());
        sim.close();
    }

    @Test void shrinkingAndRegrowingThePopulationRebuildsFromCurrentPositions() {
        UUID nearby = spawn(1, 0, 0);
        for (int round = 0; round < 3; round++) {
            var extras = IntStream.range(0, 80).mapToObj(i -> spawn(40 + i, 0, 0)).toList();
            assertEquals(Optional.of(nearby), sim.nearestEnemy(caster, caster, 2, Set.of()));
            extras.forEach(sim::remove);
            sim.move(nearby, 100, 0, 0);
            assertTrue(sim.nearestEnemy(caster, caster, 2, Set.of()).isEmpty());
            sim.move(nearby, -2, 0, 0);
        }
        sim.close();
    }

    @Test void boundedFallbackAndSaturatedCellsHandleExtremeCoordinates() {
        for (int i = 0; i < 75; i++) spawn(100 + i, 0, 100);
        var far = spawn(1e14 + 4, 0, -1e14);
        sim.move(caster, 1e14, 0, -1e14);
        assertEquals(Optional.of(far), sim.nearestEnemy(caster, caster, 4, Set.of()));
        assertEquals(Optional.of(far), sim.nearestEnemy(caster, caster, Double.MAX_VALUE, Set.of()));
        assertEquals(List.of(far), sim.areas().select(search(caster, caster, far, new AreaShape.Sphere(4), 16, false, AreaTarget.ENEMIES)));
        var distant = spawn(-1e14, 0, -1e14);
        var from = new Vec3(-1e14 - 4, 0, -1e14);
        assertEquals(Optional.of(Collision.hit(1, distant)),
                sim.projectileWorld().trace(caster, from, sim.point(distant), 0, Set.of()));
        var grid = new SpatialIndex<String>();
        var low = new Vec3(-Double.MAX_VALUE, 0, -Double.MAX_VALUE);
        var high = new Vec3(Double.MAX_VALUE, 0, Double.MAX_VALUE);
        grid.add("lo", low);
        grid.add("hi", high);
        assertFalse(grid.visit(low, high, 0, ignored -> fail("partial scan before fallback")));
        var found = new ArrayList<String>();
        assertTrue(grid.visit(high, high, 0, found::add));
        assertEquals(List.of("hi"), found);
        sim.close();
    }

    private static AreaQuery.Search search(UUID caster, UUID center, UUID aim, AreaShape shape,
                                           int limit, boolean sight, AreaTarget target) {
        return new AreaQuery.Search(caster, center, aim, null, null, shape, limit, sight, target, AreaQuery.Sort.NEAREST, id -> true);
    }
}
