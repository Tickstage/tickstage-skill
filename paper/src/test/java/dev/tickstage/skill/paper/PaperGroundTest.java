package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.geometry.GroundPoint;
import dev.tickstage.skill.core.projectile.Vec3;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.LivingEntity;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.UUID;
import java.util.function.BiPredicate;

import static org.junit.jupiter.api.Assertions.*;

class PaperGroundTest {
    private final UUID dimension = UUID.randomUUID();
    private boolean primary = true, valid = true, dead, failTrace;
    private int rays;
    private double lastDistance;
    private Vector direction;
    private BiPredicate<Integer, Integer> loaded = (x, z) -> true;
    private final Server server = proxy(Server.class, (p, method, args) -> {
        assertEquals("isPrimaryThread", method.getName());
        return primary;
    });
    private final World world = proxy(World.class, (p, method, args) -> switch (method.getName()) {
        case "getUID" -> dimension;
        case "isChunkLoaded" -> loaded.test((int) args[0], (int) args[1]);
        case "rayTraceBlocks" -> trace(args);
        default -> throw new AssertionError(method);
    });
    private final Location eye = new Location(world, 2, 66.5, 2, -90, 45);
    private final LivingEntity caster = proxy(LivingEntity.class, (p, method, args) -> switch (method.getName()) {
        case "getServer" -> server;
        case "isValid" -> valid;
        case "isDead" -> dead;
        case "getWorld" -> world;
        case "getEyeLocation" -> eye.clone();
        default -> throw new AssertionError(method);
    });
    private RayTraceResult result = new RayTraceResult(new Vector(4, 64.5, 2), BlockFace.UP);

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }

    private RayTraceResult trace(Object[] args) {
        rays++;
        if (failTrace) throw new IllegalStateException("world no longer available");
        Location start = (Location) args[0];
        assertSame(world, start.getWorld());
        assertEquals(eye.toVector(), start.toVector());
        direction = (Vector) args[1];
        assertEquals(1, direction.length(), 1e-9);
        lastDistance = (double) args[2];
        assertEquals(FluidCollisionMode.NEVER, args[3]);
        assertEquals(true, args[4]);
        var from = new Vec3(start.getX(), start.getY(), start.getZ());
        var to = from.add(new Vec3(direction.getX(), direction.getY(), direction.getZ()).multiply(lastDistance));
        assertTrue(PaperAreas.loadedPath(from, to, loaded), "trace must stay entirely in loaded chunks");
        return result;
    }

    @Test void slabHeightAndYawSurviveTurningAndMovementAtRelease() {
        var point = PaperGround.pick(caster, 16).orElseThrow();
        assertEquals(new GroundPoint(dimension, new Vec3(4, 64.5, 2), -90), point);
        assertEquals(eye.getDirection(), direction);
        eye.setYaw(90);
        eye.setPitch(-45);
        eye.setX(4);
        assertTrue(PaperGround.reachable(caster, point, 2));
        assertEquals(new Vector(0, -1, 0), direction);
        assertTrue(lastDistance > 2, "exact range must reach the collision face");
        assertFalse(PaperGround.reachable(caster, point, 1.99));
        assertEquals(2, rays);
    }

    @Test void missesWallsCeilingsAndOutOfRangeHitsNeverProducePoints() {
        assertTrue(PaperGround.pick(caster, 2).isEmpty());
        for (var face : List.of(BlockFace.DOWN, BlockFace.WEST, BlockFace.EAST, BlockFace.NORTH, BlockFace.SOUTH)) {
            result = new RayTraceResult(new Vector(4, 64.5, 2), face);
            assertTrue(PaperGround.pick(caster, 8).isEmpty());
        }
        result = null;
        assertTrue(PaperGround.pick(caster, 8).isEmpty());
    }

    @Test void rechecksOriginalSurfaceAndOcclusionOnlyBeforeRelease() {
        var point = PaperGround.pick(caster, 8).orElseThrow();
        for (var face : List.of(BlockFace.UP, BlockFace.WEST)) {
            result = new RayTraceResult(new Vector(3, 65.5, 2), face);
            assertFalse(PaperGround.reachable(caster, point, 8));
        }
        result = null;
        assertFalse(PaperGround.reachable(caster, point, 8));
        eye.setX(100);
        assertTrue(PaperGround.active(caster, point));
        assertEquals(4, rays);
    }

    @Test void nearHitRemainsAvailableBeforeUnloadedSuffixInBothDirections() {
        loaded = (x, z) -> x == 0 && z == 0;
        assertTrue(PaperGround.pick(caster, 64).isPresent());
        assertEquals(14 * Math.sqrt(2), lastDistance, 0.001);
        eye.setX(-2);
        eye.setYaw(90);
        loaded = (x, z) -> x == -1 && z == 0;
        result = new RayTraceResult(new Vector(-4, 64.5, 2), BlockFace.UP);
        var point = PaperGround.pick(caster, 64).orElseThrow();
        assertEquals(14 * Math.sqrt(2), lastDistance, 0.001);
        assertTrue(PaperGround.active(caster, point));
        assertEquals(2, rays);
    }

    @Test void unloadedIntermediateChunkBlocksReleaseWithoutInvalidatingAnActivePoint() {
        loaded = (x, z) -> x != 1;
        var point = new GroundPoint(dimension, new Vec3(34, 64, 2), 0);
        assertTrue(PaperGround.active(caster, point));
        assertFalse(PaperGround.reachable(caster, point, 64));
        assertEquals(0, rays);
    }

    @Test void invalidActorsWorldAndUnloadedPointsDoNotQueryTerrain() {
        var point = new GroundPoint(dimension, new Vec3(-0.1, 64, 2), 0);
        var other = new GroundPoint(UUID.randomUUID(), point.position(), 0);
        assertFalse(PaperGround.reachable(caster, other, 8));
        assertFalse(PaperGround.active(caster, other));
        loaded = (x, z) -> x == 0;
        assertFalse(PaperGround.active(caster, point));
        assertFalse(PaperGround.reachable(caster, point, 8));
        loaded = (x, z) -> false;
        assertTrue(PaperGround.pick(caster, 16).isEmpty());
        loaded = (x, z) -> true;
        for (double invalid : new double[]{0, -1, 65, Double.POSITIVE_INFINITY, Double.NaN}) {
            assertTrue(PaperGround.pick(caster, invalid).isEmpty());
            assertFalse(PaperGround.reachable(caster, point, invalid));
        }
        valid = false;
        assertFalse(PaperGround.active(caster, point));
        valid = true;
        dead = true;
        assertFalse(PaperGround.reachable(caster, point, 16));
        dead = false;
        primary = false;
        assertFalse(PaperGround.active(caster, point));
        assertTrue(PaperGround.pick(caster, 16).isEmpty());
        assertEquals(0, rays);
    }

    @Test void failedWorldQueriesFailClosed() {
        var point = PaperGround.pick(caster, 8).orElseThrow();
        failTrace = true;
        assertTrue(PaperGround.pick(caster, 8).isEmpty());
        assertFalse(PaperGround.reachable(caster, point, 8));
        loaded = (x, z) -> { throw new IllegalStateException(); };
        assertFalse(PaperGround.active(caster, point));
        assertTrue(PaperGround.pick(caster, 8).isEmpty());
    }
}
