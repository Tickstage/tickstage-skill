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
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Logger;
import static org.junit.jupiter.api.Assertions.*;

class ObjectDisplaysTest {
    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }

    private static final ObjectStyle SWORD = ObjectStyle.load(
            List.of(Map.of("group", "swords", "item", "IRON_SWORD")), message -> fail(message)).get("swords");
    private final UUID actor = UUID.randomUUID();
    private boolean loaded = true, valid = true, spawnFails, teleport = true, ownerPresent = true;
    private int spawns, moves, removals, equipped, sounds;
    private final List<String> heard = new ArrayList<>();
    private final List<Double> heardX = new ArrayList<>();
    private int unloadedChunk = Integer.MIN_VALUE;
    private final List<String> tags = new ArrayList<>();
    private final UUID entityId = UUID.randomUUID();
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
        case "setItemStack" -> { assertNull(args[0]); yield null; }
        case "setTransformation" -> { transforms.add((Transformation) args[0]); yield null; }
        case "addScoreboardTag" -> { tags.add((String) args[0]); yield true; }
        case "getUniqueId" -> entityId;
        case "getLocation" -> new Location(this.world, 0, 2, 3);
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
        case "isChunkLoaded" -> { chunkQueries++; yield loaded && (int) args[0] != unloadedChunk; }
        case "spawn" -> {
            assertEquals(ItemDisplay.class, args[1]);
            spawnX.add(((Location) args[0]).getX());
            spawns++;
            if (spawnFails) throw new IllegalStateException("rejected");
            ((Consumer<ItemDisplay>) args[2]).accept(entity);
            yield entity;
        }
        case "playSound" -> {
            sounds++;
            heard.add((String) args[1]);
            heardX.add(((Location) args[0]).getX());
            yield null;
        }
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

    @Test void noConfiguredStyleMeansNoEntityNoSlotAndNoSound() {
        var d = new ObjectDisplays(server, Logger.getAnonymousLogger(), 1, true, audience, 48, null);
        d.accept(contact(1, ObjectEvent.Kind.SPAWNED, 0));
        d.tick(List.of(blue(1, 0)));
        assertEquals("", ObjectStyle.DEFAULT.item());
        assertEquals(0, spawns);
        assertEquals(0, ownerLookups);
        assertEquals(0, sounds);
        assertEquals(0, d.overflow());
        d.close();
    }

    @Test void aGroupCanUseOnlyParticlesWithoutAnyFallbackItem() {
        var styles = ObjectStyle.load(List.of(Map.of("group", "blue",
                "contact", Map.of("particle", "minecraft:crit"))), message -> fail(message));
        var seen = new ArrayList<String>();
        var d = new ObjectDisplays(server, Logger.getAnonymousLogger(), 1, false, audience, 48,
                null, styles, (at, particle, range) -> seen.add(particle), null, false);
        d.accept(contact(2, ObjectEvent.Kind.HIT, 1));
        d.tick(List.of(pose(1, 0), blue(2, 1)));
        assertEquals(List.of("minecraft:crit"), seen);
        assertEquals(List.of(1d), spawnX);
        assertEquals(0, d.degraded());
        assertEquals(0, d.overflow());
        d.close();
        assertEquals(1, removals);
    }

    @Test void tracksOneInstanceWithInterpolationAndFreesSlotsBeforeNewSpawns() {
        var d = displays(1);
        d.tick(List.of(pose(1, 0), pose(2, 0)));
        assertEquals(1, d.size());
        assertEquals(1, equipped);
        d.tick(List.of(pose(1, 2)));
        d.tick(List.of(pose(1, 2)));
        assertEquals(1, moves);
        assertEquals(1, transforms.size());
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
        d.tick(poses);
        assertEquals(1, sounds, "contact alone does not imply damage");
        d.accept(new ObjectEvent(2, 1, actor, "swords", ObjectEvent.Kind.DAMAGED, "return", null));
        d.accept(new ObjectEvent(2, 2, actor, "swords", ObjectEvent.Kind.STATE_CHANGED, "return", "recall"));
        d.tick(poses);
        assertEquals(3, sounds);
        d.close();
    }

    private ObjectDisplays signals(int limit) {
        var styles = ObjectStyle.load(List.of(Map.of("group", "blue",
                "contact", Map.of("sound", "test:contact"), "blocked", Map.of("sound", "test:blocked"),
                "arrived", Map.of("sound", "test:arrived"), "damaged", Map.of("sound", "test:damage"))),
                message -> fail(message));
        return new ObjectDisplays(server, Logger.getAnonymousLogger(), limit, true, audience, 48,
                display -> equipped++, styles, null, null, false);
    }

    private Pose blue(long id, double x) {
        return new Pose(id, actor, new Vec3(x, 2, 3), "blue", new Vec3(1, 0, 0));
    }

    private ObjectEvent contact(long id, ObjectEvent.Kind kind, double x) {
        return new ObjectEvent(tick, id, actor, "blue", kind, "return", null, 7, new Vec3(x, 2, 3));
    }

    @Test void optionalSignalsUseExactPointsAndSeparateTouchFromDamageAndReturn() {
        var d = signals(2);
        var poses = List.of(blue(1, 1), blue(2, 2));
        d.accept(contact(1, ObjectEvent.Kind.HIT, 3));
        d.accept(contact(2, ObjectEvent.Kind.HIT, 4));
        assertTrue(heard.isEmpty());
        d.tick(poses);
        assertEquals(List.of("test:contact"), heard);
        tick++;
        d.accept(contact(1, ObjectEvent.Kind.HIT, 5));
        d.accept(contact(1, ObjectEvent.Kind.DAMAGED, 5));
        d.accept(contact(2, ObjectEvent.Kind.BLOCKED, 6));
        d.tick(poses);
        tick++;
        d.accept(contact(2, ObjectEvent.Kind.ARRIVED, 7));
        d.tick(poses);
        d.tick(poses);
        assertEquals(List.of("test:contact", "test:contact", "test:damage", "test:blocked", "test:arrived"), heard);
        assertEquals(List.of(3d, 5d, 5d, 6d, 7d), heardX);
        d.close();
    }

    @Test void cullingAndChunkChecksApplyAtTheSignalPointWithoutDeferredReplay() {
        var d = signals(1);
        var poses = List.of(blue(1, 1), blue(2, 2));
        unloadedChunk = 1;
        d.accept(contact(1, ObjectEvent.Kind.BLOCKED, 16));
        d.accept(contact(1, ObjectEvent.Kind.HIT, 49));
        d.accept(contact(2, ObjectEvent.Kind.ARRIVED, 2));
        d.tick(poses);
        assertEquals(1, d.overflow());
        assertEquals(1, d.size());
        viewerPresent = false;
        tick++;
        d.accept(contact(1, ObjectEvent.Kind.HIT, 1));
        d.tick(poses);
        assertEquals(0, d.size());
        viewerPresent = true;
        tick++;
        d.tick(poses);
        assertTrue(heard.isEmpty());
        d.close();
    }

    @Test void optInSignalsAreSilentByDefaultAndRespectSharedVoiceCap() {
        var d = displays(1);
        d.accept(contact(1, ObjectEvent.Kind.BLOCKED, 0));
        d.accept(contact(1, ObjectEvent.Kind.ARRIVED, 0));
        d.accept(contact(1, ObjectEvent.Kind.HIT, 0));
        d.tick(List.of(blue(1, 0)));
        assertTrue(heard.isEmpty());
        d.close();
        var rows = new ArrayList<Map<?, ?>>();
        var poses = new ArrayList<Pose>();
        for (int i = 0; i < 20; i++) {
            String group = "group" + i;
            rows.add(Map.of("group", group, "contact", Map.of("sound", "test:contact")));
            poses.add(new Pose(i, actor, new Vec3(i, 2, 3), group, new Vec3(1, 0, 0)));
        }
        var many = new ObjectDisplays(server, Logger.getAnonymousLogger(), 20, true, audience, 48,
                display -> equipped++, ObjectStyle.load(rows, message -> fail(message)), null, null, false);
        for (var pose : poses)
            many.accept(new ObjectEvent(tick, pose.id(), actor, pose.group(), ObjectEvent.Kind.HIT, "return", null));
        many.tick(poses);
        assertEquals(16, sounds);
        many.close();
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

    @Test void groupTransformsAndEffectsFollowTheirOwnLifetimes() {
        var styles = ObjectStyle.load(List.of(
                Map.of("group", "blue:sword", "item", "IRON_SWORD", "fxp", "blue:trail", "scale", 1.5,
                        "offset", List.of(0, 0, 2), "destroy", Map.of("sound", "minecraft:entity.item.break")),
                Map.of("group", "blue:gem", "item", "AMETHYST_SHARD", "scale", .6, "facing", "fixed",
                        "rotation", List.of(90, 0, 0))), message -> fail(message));
        var instance = UUID.randomUUID();
        var starts = new ArrayList<String>();
        var stops = new ArrayList<UUID>();
        var d = new ObjectDisplays(server, Logger.getAnonymousLogger(), 4, true, audience, 48,
                display -> equipped++, styles, null, new ObjectDisplays.Attachment() {
                    public UUID start(String key, UUID owner, UUID anchor) {
                        assertEquals(actor, owner);
                        assertEquals(entityId, anchor);
                        starts.add(key);
                        return instance;
                    }
                    public boolean active(UUID id) { return instance.equals(id) && stops.isEmpty(); }
                    public void stop(UUID id) { stops.add(id); }
                }, false);
        Vec3 point = new Vec3(0, 2, 3), direction = new Vec3(1, 0, 0);
        var sword = new Pose(1, actor, point, "blue:sword", direction);
        var gem = new Pose(2, actor, point, "blue:gem", direction);
        d.tick(List.of(sword, gem));
        d.tick(List.of(sword, gem));
        assertEquals(List.of("blue:trail"), starts);
        assertEquals(1, d.attached());
        assertTrue(tags.contains("tickstage_group_blue:gem"));
        assertTrue(tags.contains("tickstage_group_blue:sword"));
        assertEquals(1.5f, transforms.getFirst().getScale().x);
        assertEquals(.6f, transforms.getLast().getScale().x);
        assertEquals(2, transforms.getFirst().getTranslation().x, 1e-5);
        assertEquals(0, transforms.getFirst().getTranslation().z, 1e-5);
        d.accept(new ObjectEvent(4, 1, actor, "blue:sword", ObjectEvent.Kind.EXPIRED, "orbit", null));
        d.tick(List.of(gem));
        assertEquals(1, sounds);
        assertEquals(List.of(instance), stops);
        assertEquals(0, d.attached());
        d.close();
        assertEquals(1, stops.size());
    }

    @Test void missingPlaybackKeepsItemAndIsNotRetriedEveryTick() {
        var styles = ObjectStyle.load(List.of(Map.of("group", "blue", "fxp", "missing")), message -> fail(message));
        var d = new ObjectDisplays(server, Logger.getAnonymousLogger(), 4, false, audience, 48,
                display -> equipped++, styles, null, new ObjectDisplays.Attachment() {
                    public UUID start(String key, UUID owner, UUID anchor) { return null; }
                    public boolean active(UUID id) { return fail(); }
                    public void stop(UUID id) { fail(); }
                }, false);
        var pose = new Pose(1, actor, new Vec3(0, 2, 3), "blue", new Vec3(0, 1, 0));
        d.tick(List.of(pose));
        d.tick(List.of(pose));
        assertEquals(1, d.degraded());
        assertEquals(1, d.size());
        d.close();
    }

    @Test void audienceLossStopsFollowingPlaybackAndNeverPlaysDestroyOnCulling() {
        var styles = ObjectStyle.load(List.of(Map.of("group", "blue", "fxp", "blue:trail",
                "destroy", Map.of("sound", "minecraft:entity.item.break"))), message -> fail(message));
        var starts = new ArrayList<UUID>();
        var stops = new ArrayList<UUID>();
        var d = new ObjectDisplays(server, Logger.getAnonymousLogger(), 4, true, audience, 48,
                display -> equipped++, styles, null, new ObjectDisplays.Attachment() {
                    public UUID start(String key, UUID owner, UUID anchor) {
                        starts.add(UUID.randomUUID());
                        return starts.getLast();
                    }
                    public boolean active(UUID id) { return !stops.contains(id); }
                    public void stop(UUID id) { stops.add(id); }
                }, false);
        var pose = new Pose(1, actor, new Vec3(0, 2, 3), "blue", new Vec3(0, 1, 0));
        d.tick(List.of(pose));
        assertEquals(1, d.attached());
        viewerPresent = false;
        tick++;
        d.tick(List.of(pose));
        assertEquals(0, d.attached());
        assertEquals(0, sounds);
        assertEquals(1, stops.size());
        viewerPresent = true;
        tick++;
        d.tick(List.of(pose));
        assertEquals(1, d.attached());
        loaded = false;
        d.tick(List.of(pose));
        assertEquals(0, d.size());
        assertEquals(2, starts.size());
        assertEquals(starts, stops);
        assertEquals(0, sounds);
    }

    @Test void malformedVisualsCannotDisableOtherGroups() {
        var warnings = new ArrayList<String>();
        var styles = ObjectStyle.load(List.of(Map.of("group", "a", "offset", List.of(1, 2)),
                Map.of("group", "b", "scale", -1), Map.of("group", "c", "facing", "velocity"),
                Map.of("group", "c", "scale", 2)), warnings::add);
        assertEquals(3, warnings.size());
        assertEquals(1, styles.size());
        assertEquals(ObjectStyle.Facing.VELOCITY, styles.get("c").facing());
    }

    // Match Minecraft 1.21.11 ItemDisplayRenderer: pose stack Y(pi) precedes drawing the sprite.
    private static Vector3f clientBlade(Transformation transform) {
        return new Vector3f(1, 1, 0).normalize().rotateY((float) Math.PI).rotate(transform.getLeftRotation());
    }

    @Test void actualClientBladeAndTipStayOnTheTracedAxis() {
        for (var delta : List.of(new Vec3(1, 0, 0), new Vec3(-1, 0, 0), new Vec3(0, 0, 1),
                new Vec3(0, 0, -1), new Vec3(0, 1, 0), new Vec3(0, -1, 0),
                new Vec3(-1, 3, 2), new Vec3(2, -3, 1))) {
            var transform = ObjectDisplays.transform(delta, SWORD, .62, null);
            var blade = clientBlade(transform);
            var expected = delta.normalize();
            assertEquals(expected.x(), blade.x, 1e-5);
            assertEquals(expected.y(), blade.y, 1e-5);
            assertEquals(expected.z(), blade.z, 1e-5);
            assertEquals(0, blade.mul(.62f).add(transform.getTranslation()).length(), 1e-5);
        }
    }

    @Test void verticalAndYawSeamsDoNotSpinBladeOnItsAxis() {
        for (var crossing : List.of(List.of(new Vec3(.001, 1, 0), new Vec3(-.001, 1, 0)),
                List.of(new Vec3(0, -1, .001), new Vec3(0, -1, -.001)),
                List.of(new Vec3(.001, 0, -1), new Vec3(-.001, 0, -1)))) {
            Quaternionf first = ObjectDisplays.transform(crossing.getFirst(), SWORD).getLeftRotation();
            var next = ObjectDisplays.transform(crossing.getLast(), SWORD, .62, first);
            assertTrue(first.dot(next.getLeftRotation()) > .99999);
            var expected = crossing.getLast().normalize();
            assertEquals(expected.x(), clientBlade(next).x, 1e-5);
            assertEquals(expected.y(), clientBlade(next).y, 1e-5);
            assertEquals(expected.z(), clientBlade(next).z, 1e-5);
        }
    }

    @Test void tipOffsetUsesBlocksAndKeepsTheTipPivotUnderAuthoredRotation() {
        var warnings = new ArrayList<String>();
        var styles = ObjectStyle.load(List.of(
                Map.of("group", "s", "item", "IRON_SWORD", "offset", List.of(0, 1, 0), "rotation", List.of(90, 0, 0),
                        "tip-offset", .9, "scale", 2.0),
                Map.of("group", "zero", "tip-offset", 0),
                Map.of("group", "invalid", "tip-offset", -1),
                Map.of("group", "bad", "tip-offset", 9),
                Map.of("group", "notfinite", "tip-offset", Double.NaN)), warnings::add);
        assertEquals(3, warnings.size());
        assertEquals(2, styles.size());
        var axis = new Vec3(0, 0, 1);
        var transform = ObjectDisplays.transform(axis, styles.get("s"), .62, null);
        assertEquals(1, clientBlade(transform).x, 1e-5);
        assertEquals(-.9f, transform.getTranslation().x, 1e-5);
        assertEquals(1f, transform.getTranslation().y, 1e-5);
        assertEquals(0f, transform.getTranslation().z, 1e-5);
        assertEquals(2f, transform.getScale().z);
        assertEquals(0f, ObjectDisplays.transform(axis, styles.get("zero"), .62, null).getTranslation().length());
        assertEquals(0f, ObjectDisplays.transform(axis).getTranslation().length());
    }

    @Test void stationaryAimChangesPivotTheModelWithoutTeleportingTheAnchor() {
        var d = displays(1);
        var at = new Vec3(0, 2, 3);
        var first = new Pose(1, actor, at, "swords", new Vec3(1, 0, 0), .62);
        var next = new Pose(1, actor, at, "swords", new Vec3(0, 0, -1), .62);
        d.tick(List.of(first));
        d.tick(List.of(next));
        d.tick(List.of(next));
        assertEquals(1, spawns);
        assertEquals(0, moves);
        assertEquals(2, transforms.size());
        assertEquals(-.62f, transforms.getFirst().getTranslation().x, 1e-5);
        assertEquals(.62f, transforms.getLast().getTranslation().z, 1e-5);
        d.close();
    }

    private Pose flight(String state, double x) {
        return new Pose(1, actor, new Vec3(x, 2, 3), "a", new Vec3(1, 0, 0), .62, state);
    }

    @Test void phaseTransitionsReuseDisplayAndPlaybackEvenWithoutMotion() {
        var styles = ObjectStyle.load(List.of(Map.of("group", "a", "fxp", "a:attach", "phases", Map.of(
                "formation", Map.of("item", "GOLDEN_SWORD", "scale", 1.25),
                "aim", Map.of("item", "GOLDEN_SWORD", "scale", 1.5, "tip-offset", .82,
                        "enter", Map.of("sound", "minecraft:block.note_block.chime")),
                "seek", Map.of("item", "DIAMOND_SWORD")))), message -> fail(message));
        var starts = new ArrayList<UUID>();
        var stops = new ArrayList<UUID>();
        var d = new ObjectDisplays(server, Logger.getAnonymousLogger(), 4, true, audience, 48,
                display -> equipped++, styles, null, new ObjectDisplays.Attachment() {
                    public UUID start(String key, UUID owner, UUID anchor) { starts.add(anchor); return anchor; }
                    public boolean active(UUID id) { return true; }
                    public void stop(UUID id) { stops.add(id); }
                }, false);
        d.tick(List.of(flight("orbit", 0)));
        d.tick(List.of(flight("formation", 0)));
        d.tick(List.of(flight("aim", 0)));
        d.tick(List.of(flight("aim", 0)));
        assertEquals(2, equipped);
        assertEquals(3, transforms.size());
        assertEquals(1.5, transforms.getLast().getScale().x);
        assertEquals(-.82, transforms.getLast().getTranslation().x, 1e-5);
        assertEquals(0, moves);
        assertEquals(List.of("minecraft:block.note_block.chime"), heard);
        d.tick(List.of(flight("seek", 1)));
        d.tick(List.of(flight("return", 0)));
        assertEquals(4, equipped);
        assertEquals(1.05, transforms.getLast().getScale().x, 1e-5);
        assertEquals(1, spawns);
        assertEquals(List.of(entityId), starts);
        assertTrue(stops.isEmpty());
        d.close();
        assertEquals(List.of(entityId), stops);
        assertEquals(1, removals);
    }

    @Test void trailsUsePriorLoadedPointObeyIntervalAndDropWithoutReplay() {
        var styles = ObjectStyle.load(List.of(Map.of("group", "a", "phases", Map.of(
                "seek", Map.of("trail", "a:trail", "interval", 2, "enter", Map.of("particle", "a:start"))))),
                message -> fail(message));
        var calls = new ArrayList<String>();
        var d = new ObjectDisplays(server, Logger.getAnonymousLogger(), 2, true, audience, 48,
                display -> equipped++, styles, (at, key, range) -> {
                    assertEquals(48, range);
                    calls.add(key + "@" + at.getX());
                    return !key.equals("a:trail"); // budget denied
                }, null, false);
        d.tick(List.of(flight("orbit", 0)));
        tick = 1;
        d.tick(List.of(flight("seek", 1)));
        tick = 2;
        d.tick(List.of(flight("seek", 2)));
        tick = 3;
        d.tick(List.of(flight("seek", 2))); // stationary
        assertEquals(List.of("a:start@1.0", "a:trail@0.0"), calls);
        assertEquals(1, d.degraded());
        assertEquals(1, d.size());
        tick = 5;
        unloadedChunk = 0;
        d.tick(List.of(flight("seek", 16)));
        tick = 7;
        viewerPresent = false;
        d.tick(List.of(flight("seek", 17)));
        assertEquals(0, d.size());
        tick = 9;
        viewerPresent = true;
        d.tick(List.of(flight("seek", 18)));
        assertEquals(2, calls.size());
        assertEquals(0, d.failures());
        d.close();
    }

    @Test void invalidPhasesAreIsolatedAndMaterialChangesClearInheritedModel() {
        var warnings = new ArrayList<String>();
        var style = ObjectStyle.load(List.of(Map.of("group", "a", "scale", .8, "item-model", "a:base",
                "phases", Map.of("badstate", Map.of(), "orbit", Map.of("interval", 1.2),
                        "formation", Map.of("scale", -1), "guard", Map.of("facing", "fixed"),
                        "aim", Map.of("item", "GOLDEN_SWORD"), "seek", Map.of("item-model", "a:arrow"),
                        "return", Map.of("interval", 41)))), warnings::add).get("a");
        assertEquals(4, warnings.size());
        assertEquals(3, style.phases().size());
        assertEquals("a:base", style.phases().get("guard").appearance().model());
        var aim = style.phases().get("aim").appearance();
        assertEquals("GOLDEN_SWORD", aim.item());
        assertEquals("", aim.model());
        assertEquals(.8f, aim.scale());
        assertEquals("a:arrow", style.phases().get("seek").appearance().model());
    }
}
