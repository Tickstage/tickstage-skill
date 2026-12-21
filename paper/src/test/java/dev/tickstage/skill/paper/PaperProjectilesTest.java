package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.projectile.Vec3;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PaperProjectilesTest {
    private final UUID actor = UUID.randomUUID();
    private boolean loaded = true, valid = true, online = true, dead;
    private GameMode mode = GameMode.SURVIVAL;
    private final World world = proxy(World.class, (p, method, args) -> switch (method.getName()) {
        case "isChunkLoaded" -> {
            assertEquals(-1, args[0]);
            assertEquals(1, args[1]);
            yield loaded;
        }
        case "rayTraceBlocks" -> {
            var start = ((Location) args[0]).toVector();
            assertEquals(new Vector(-1.25, 63.62, 16.875), start);
            yield new RayTraceResult(start.add(new Vector(0, 0, .125)));
        }
        case "getNearbyEntities" -> List.of();
        default -> throw new AssertionError(method);
    });
    private Location eye = new Location(world, -1.25, 63.62, 16.875);
    private final Player player = proxy(Player.class, (p, method, args) -> switch (method.getName()) {
        case "isValid" -> valid;
        case "isOnline" -> online;
        case "isDead" -> dead;
        case "getGameMode" -> mode;
        case "getWorld" -> world;
        case "getEyeLocation" -> eye;
        default -> throw new AssertionError(method);
    });
    private final Server server = proxy(Server.class, (p, method, args) -> {
        assertEquals("getEntity", method.getName());
        return actor.equals(args[0]) ? player : null;
    });
    private final PaperProjectiles shots = new PaperCombatWorld(server, null, null, null, null, null).projectileWorld();

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }

    @Test void originStartsAtTheEyeAndIncludesTheWallDirectlyInFront() {
        var aim = shots.aim(actor).orElseThrow();
        assertEquals(new Vec3(-1.25, 63.62, 16.875), aim.origin());
        var contact = shots.trace(actor, aim.origin(), aim.origin().add(aim.direction()), 0, Set.of()).orElseThrow();
        assertNull(contact.target());
        assertFalse(contact.unavailable());
        assertEquals(.125, contact.fraction(), 1e-10);
    }

    @Test void unloadedTerrainStopsTheShotWithoutInventingABlockImpact() {
        var aim = shots.aim(actor).orElseThrow();
        loaded = false;
        var end = aim.origin().add(aim.direction());
        var boundary = shots.trace(actor, aim.origin(), end, 0, Set.of()).orElseThrow();
        assertTrue(boundary.unavailable());
        assertEquals(0, boundary.fraction());
        assertEquals(0, shots.terrainFraction(actor, aim.origin(), end, 0));
    }

    @Test void eachSampleCapturesTheCurrentPoseWithoutChangingEarlierShots() {
        var first = shots.aim(actor).orElseThrow();
        eye.setYaw(90);
        eye.setY(65);
        var second = shots.aim(actor).orElseThrow();
        assertEquals(63.62, first.origin().y());
        assertEquals(1, first.direction().z(), 1e-10);
        assertEquals(65, second.origin().y());
        assertEquals(-1, second.direction().x(), 1e-10);
        eye.setYaw(-90);
        eye.setPitch(30);
        var diagonal = shots.aim(actor).orElseThrow().direction();
        assertEquals(Math.sqrt(.75), diagonal.x(), 1e-10);
        assertEquals(-.5, diagonal.y(), 1e-10);
        eye.setPitch(-90);
        assertEquals(1, shots.aim(actor).orElseThrow().direction().y(), 1e-10);
    }

    @Test void unavailableActorsHaveNoAim() {
        assertTrue(shots.aim(null).isEmpty());
        assertTrue(shots.aim(UUID.randomUUID()).isEmpty());
        valid = false;
        assertTrue(shots.aim(actor).isEmpty());
        valid = true;
        dead = true;
        assertTrue(shots.aim(actor).isEmpty());
        dead = false;
        online = false;
        assertTrue(shots.aim(actor).isEmpty());
        online = true;
        mode = GameMode.SPECTATOR;
        assertTrue(shots.aim(actor).isEmpty());
    }

    @Test void invalidPoseAndUnloadedChunkAreRejectedWithoutLoading() {
        loaded = false;
        assertTrue(shots.aim(actor).isEmpty());
        loaded = true;
        eye.setYaw(Float.NaN);
        assertTrue(shots.aim(actor).isEmpty());
        eye.setYaw(0);
        eye.setX(Double.POSITIVE_INFINITY);
        assertTrue(shots.aim(actor).isEmpty());
        eye = new Location(world, -1, 70, 17) {
            @Override public Vector getDirection() { return new Vector(); }
        };
        assertTrue(shots.aim(actor).isEmpty());
        eye = new Location(null, 0, 0, 0);
        assertTrue(shots.aim(actor).isEmpty());
        eye = null;
        assertTrue(shots.aim(actor).isEmpty());
    }
}
