package dev.tickstage.skill.simulation;

import dev.tickstage.skill.core.projectile.Aabb;
import dev.tickstage.skill.core.projectile.Collision;
import dev.tickstage.skill.core.projectile.Vec3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import java.util.Set;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class HitboxTraceTest {
    private final SkillSimulation sim = new SkillSimulation();
    private final UUID owner = sim.spawn("blue", 100, 0, 0, 0);
    private final Vec3 from = new Vec3(0, 0, 0);
    private final Vec3 to = new Vec3(20, 0, 0);

    @AfterEach void close() { sim.close(); }

    private Collision trace(double radius, UUID... excluded) {
        return sim.projectileWorld().trace(owner, from, to, radius, Set.of(excluded)).orElse(null);
    }

    @Test void sweptVolumeUsesFullDimensionsPlusRadiusAndRestoresPointMode() {
        UUID mob = sim.spawn("red", 100, 10, 1.0, .375);
        assertNull(trace(.125));
        sim.setHitbox(mob, .5, 1.75);
        assertNull(trace(.124));
        assertEquals(Collision.hit(9.625 / 20, mob), trace(.125));
        assertNull(trace(.125, mob));
        sim.move(mob, .125, 0, 0);
        assertEquals(Collision.hit(0, mob), trace(0));
        sim.setHitbox(mob, 0, 0);
        assertEquals(Collision.hit(.125 / 20, mob), trace(0));
    }

    @Test void firstSurfaceWinsEvenWhenCenterIsFartherAndWallWinsTies() {
        var small = sim.spawn("red", 100, 5, 0, 0);
        var wide = sim.spawn("red", 100, 6, 0, 0);
        sim.setHitbox(wide, 4, 2);
        assertEquals(Collision.hit(.2, wide), trace(0));
        assertEquals(Collision.hit(.25, small), trace(0, wide));
        sim.projectileWorld().addObstacle(new Aabb(new Vec3(4, -1, -1), new Vec3(5, 1, 1)));
        assertEquals(Collision.block(.2), trace(0));
        assertEquals(Collision.block(3.5 / 20), trace(.5));
    }

    @Test void indexedTraceIncludesNeighborCellsAndTracksMovementResizeAndRemoval() {
        for (int i = 0; i < 70; i++) sim.spawn("blue", 100, i, 0, 0);
        var a = sim.spawn("red", 100, 5, 0, 4.125);
        var b = sim.spawn("red", 100, 7, 0, 4.125);
        sim.setHitbox(a, 8, 1);
        sim.setHitbox(b, 8, 1);
        assertEquals(a, trace(.125).target());
        sim.remove(a);
        assertEquals(b, trace(.125).target());
        sim.move(b, 7, 0, 10);
        assertNull(trace(.125));
        sim.setHitbox(b, 20, 1);
        assertEquals(b, trace(.125).target());
        sim.setHitbox(b, .6, 1.8);
        assertNull(trace(.125));
        assertEquals(.3, sim.maxHalfWidth());
        sim.remove(b);
        assertEquals(0, sim.maxHalfWidth());
    }

    @Test void returnPathIgnoresActorsButDetectsWallsBehindThemAndRadiusGrazes() {
        var world = sim.projectileWorld();
        UUID enemy = sim.spawn("red", 100, 1, 0, 0);
        sim.setHitbox(enemy, .6, 1.8);
        assertFalse(world.obstructed(owner, from, to, .5));
        world.addObstacle(new Aabb(new Vec3(5, .5, -1), new Vec3(6, 2, 1)));
        assertEquals(enemy, trace(.5).target());
        assertTrue(world.obstructed(owner, from, to, .5));
        assertFalse(world.obstructed(owner, from, to, .499));
        assertThrows(IllegalArgumentException.class, () -> world.obstructed(owner, from, to, Double.NaN));
    }

    @Test void invalidResizeLeavesOldBoxUnchanged() {
        var mob = sim.spawn("red", 100, 10, .5, 0);
        sim.setHitbox(mob, 1, 2);
        for (double invalid : new double[]{Double.NaN, Double.POSITIVE_INFINITY, -1, 0}) {
            assertThrows(IllegalArgumentException.class, () -> sim.setHitbox(mob, invalid, 2));
            assertThrows(IllegalArgumentException.class, () -> sim.setHitbox(mob, 1, invalid));
        }
        assertEquals(Collision.hit(9.5 / 20, mob), trace(0));
    }
}
