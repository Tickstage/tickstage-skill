package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.object.ObjectEngine.Pose;
import dev.tickstage.skill.core.object.ObjectEvent;
import dev.tickstage.skill.core.projectile.Vec3;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.util.Transformation;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Logger;
import static org.junit.jupiter.api.Assertions.*;

class ObjectDisplaysTest {
    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }

    private final UUID actor = UUID.randomUUID();
    private boolean loaded = true, valid = true, spawnFails, teleport = true, ownerPresent = true;
    private int spawns, moves, removals, equipped, sounds;
    private int scans, reads, ownerLookups, tick, chunkQueries;
    private boolean viewerPresent = true, removalFails;
    private final UUID second = UUID.randomUUID();
    private final List<Double> spawnX = new ArrayList<>();
    private final List<Transformation> transforms = new ArrayList<>();
    private final ItemDisplay entity = proxy(ItemDisplay.class, (p, method, args) -> switch (method.getName()) {
        case "isValid" -> valid;
        case "getWorld" -> this.world;
        case "setPersistent", "setGravity" -> { assertEquals(false, args[0]); yield null; }
        case "setTeleportDuration", "setInterpolationDuration" -> { assertEquals(1, args[0]); yield null; }
        case "setInterpolationDelay", "setItemDisplayTransform", "setBillboard" -> null;
        case "setTransformation" -> { transforms.add((Transformation) args[0]); yield null; }
        case "addScoreboardTag" -> { assertEquals(ObjectDisplays.TAG, args[0]); yield true; }
        case "teleport" -> { moves++; yield teleport; }
        case "remove" -> {
            if (removalFails) throw new IllegalStateException("remove failed");
            removals++;
            yield null;
        }
        default -> throw new AssertionError(method);
    });
    @SuppressWarnings("unchecked")
    private final World world = proxy(World.class, (p, method, args) -> switch (method.getName()) {
        case "isChunkLoaded" -> { chunkQueries++; yield loaded; }
        case "spawn" -> {
            assertEquals(ItemDisplay.class, args[1]);
            spawnX.add(((Location) args[0]).getX());
            spawns++;
            if (spawnFails) throw new IllegalStateException("rejected");
            ((Consumer<ItemDisplay>) args[2]).accept(entity);
            yield entity;
        }
        case "playSound" -> { sounds++; yield null; }
        default -> throw new AssertionError(method);
    });
    private final LivingEntity owner = proxy(LivingEntity.class, (p, method, args) -> switch (method.getName()) {
        case "isValid" -> true;
        case "isDead" -> false;
        case "getWorld" -> world;
        default -> throw new AssertionError(method);
    });
    private Location view = new Location(world, 0, 2, 3);
    private final Player spectator = proxy(Player.class, (p, method, args) -> switch (method.getName()) {
        case "isOnline" -> true;
        case "getGameMode" -> org.bukkit.GameMode.SPECTATOR;
        case "getLocation" -> { reads++; yield view; }
        default -> throw new AssertionError(method);
    });
    private final Server server = proxy(Server.class, (p, method, args) -> switch (method.getName()) {
        case "getCurrentTick" -> tick;
        case "getOnlinePlayers" -> { scans++; yield viewerPresent ? List.of(spectator) : List.of(); }
        case "getEntity" -> {
            ownerLookups++;
            yield ownerPresent && (actor.equals(args[0]) || second.equals(args[0])) ? owner : null;
        }
        default -> throw new AssertionError(method);
    });
    private final ParticleViewers audience = new ParticleViewers(server);

    private ObjectDisplays displays(int limit) {
        var log = Logger.getAnonymousLogger();
        log.setUseParentHandlers(false);
        return new ObjectDisplays(server, log, limit, true, audience, 48, display -> equipped++);
    }

    private Pose pose(long id, double x) { return new Pose(id, actor, new Vec3(x, 2, 3)); }

    @Test void tracksOneInstanceWithInterpolationAndFreesSlotsBeforeNewSpawns() {
        var d = displays(1);
        d.tick(List.of(pose(1, 0), pose(2, 0)));
        assertEquals(1, d.size());
        assertEquals(1, equipped);
        d.tick(List.of(pose(1, 2)));
        d.tick(List.of(pose(1, 2)));
        assertEquals(1, moves);
        assertEquals(2, transforms.size());
        d.tick(List.of(pose(2, 0)));
        assertEquals(2, spawns);
        assertEquals(1, removals);
        d.tick(List.of());
        assertEquals(2, removals);
        d.tick(List.of(pose(3, 0)));
        d.close();
        d.close();
        d.tick(List.of(pose(4, 0)));
        assertEquals(3, removals);
        assertEquals(3, spawns);
        assertEquals(0, d.size());
    }

    @Test void noChunkLoadsOrStaleDisplaysWhenOwnerOrDestinationDisappears() {
        var d = displays(1);
        d.tick(List.of(pose(1, 0)));
        loaded = false;
        d.tick(List.of(pose(1, 2)));
        assertEquals(0, moves);
        assertEquals(1, removals);
        loaded = true;
        d.tick(List.of(pose(1, 0)));
        ownerPresent = false;
        d.tick(List.of(pose(1, 1)));
        assertEquals(2, removals);
        assertEquals(0, d.size());
    }

    @Test void displayFailuresAreIsolatedAndRetryOnNextSnapshot() {
        var d = displays(1);
        spawnFails = true;
        d.tick(List.of(pose(1, 0)));
        assertEquals(1, d.failures());
        spawnFails = false;
        d.tick(List.of(pose(1, 0)));
        assertEquals(1, d.size());
        teleport = false;
        d.tick(List.of(pose(1, 1)));
        assertEquals(0, d.size());
        assertEquals(1, removals);
    }

    @Test void soundsCoalescePerOwnerAndNeverPlayDuringCombatDispatch() {
        var d = displays(12);
        var poses = new ArrayList<Pose>();
        for (int i = 0; i < 12; i++) {
            poses.add(pose(i, 0));
            d.accept(new ObjectEvent(1, i, actor, "swords", ObjectEvent.Kind.SPAWNED, "orbit", null));
        }
        assertEquals(0, sounds);
        d.tick(poses);
        assertEquals(1, sounds);
        d.accept(new ObjectEvent(2, 1, actor, "swords", ObjectEvent.Kind.HIT, "return", null));
        d.accept(new ObjectEvent(2, 2, actor, "swords", ObjectEvent.Kind.STATE_CHANGED, "return", "recall"));
        d.tick(poses);
        assertEquals(3, sounds);
        d.close();
    }

    @Test void absentAudienceDoesNotTouchOwnersOrChunksAndStaleDisplaysAreReleased() {
        var d = displays(4);
        viewerPresent = false;
        var poses = List.of(pose(1, 0), pose(2, 1));
        d.tick(poses);
        assertEquals(0, ownerLookups);
        assertEquals(0, chunkQueries);
        assertEquals(0, spawns);
        viewerPresent = true;
        tick++;
        d.tick(poses);
        assertEquals(2, d.size());
        viewerPresent = false;
        tick++;
        d.tick(poses);
        assertEquals(0, d.size());
        assertEquals(2, d.removed());
        assertEquals(2, d.created());
    }

    @Test void spectatorCanSeeExactRangeButNotVerticalOrOtherWorldOutliers() {
        var d = displays(1);
        var poses = List.of(pose(1, 96), pose(2, 48));
        d.tick(poses);
        assertEquals(List.of(48d), spawnX);
        assertEquals(1, d.culled());
        assertEquals(0, d.overflow());
        view.setY(2.1);
        tick++;
        d.tick(poses);
        assertEquals(2, d.culled());
        assertEquals(0, d.size());
        view.setY(2);
        view.setWorld(proxy(World.class, (p, method, args) -> { throw new AssertionError(method); }));
        tick++;
        d.tick(poses);
        assertEquals(0, d.size());
        assertEquals(2, d.culled());
    }

    @Test void actorsShareSlotsAndRotateExcessWithoutRespawningEveryTick() {
        var d = displays(3);
        var poses = List.of(pose(1, 1), pose(2, 2), pose(3, 3),
                new Pose(4, second, new Vec3(4, 2, 3)), new Pose(5, second, new Vec3(5, 2, 3)));
        d.tick(poses);
        assertEquals(List.of(1d, 4d, 2d), spawnX);
        assertEquals(2, d.overflow());
        tick = 19;
        d.tick(poses);
        assertEquals(3, spawns);
        assertEquals(0, removals);
        tick = 20;
        d.tick(poses);
        assertEquals(List.of(1d, 4d, 2d, 5d), spawnX);
        assertEquals(1, removals);
        assertEquals(3, d.size());
    }

    @Test void onePlayerSampleAndOneOwnerLookupForThousandsOfObjects() {
        var d = displays(4);
        var poses = new ArrayList<Pose>();
        for (int i = 0; i < 10000; i++) poses.add(pose(i, i + 60));
        poses.add(pose(10000, 1));
        // Particles and object displays share the same sample.
        assertTrue(audience.any());
        d.tick(poses);
        assertEquals(1, scans);
        assertEquals(1, reads);
        assertEquals(1, ownerLookups);
        assertEquals(10000, d.culled());
        assertEquals(1, spawns);
        assertEquals(1, d.size());
    }

    @Test void transientRemovalFailureRetainsSlotAndIsRetried() {
        var d = displays(1);
        d.tick(List.of(pose(1, 0)));
        removalFails = true;
        d.tick(List.of(pose(2, 1)));
        assertEquals(1, d.size());
        assertEquals(1, spawns);
        assertEquals(1, d.failures());
        removalFails = false;
        d.tick(List.of(pose(2, 1)));
        assertEquals(1, d.removed());
        assertEquals(2, d.created());
    }

    @Test void bladeFollowsHorizontalAndVerticalWorldDisplacements() {
        for (var delta : List.of(new Vec3(1, 0, 0), new Vec3(0, -1, 0), new Vec3(-1, 3, 2))) {
            var blade = new Vector3f(1, 1, 0).normalize().rotate(ObjectDisplays.transform(delta).getLeftRotation());
            var expected = delta.normalize();
            assertEquals(expected.x(), blade.x, 1e-5);
            assertEquals(expected.y(), blade.y, 1e-5);
            assertEquals(expected.z(), blade.z, 1e-5);
        }
    }
}
