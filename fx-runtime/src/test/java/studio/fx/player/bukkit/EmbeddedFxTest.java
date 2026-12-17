package studio.fx.player.bukkit;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import studio.fx.player.PlaybackFixtures;
import studio.fx.player.format.Op;
import studio.fx.player.format.Playback;
import studio.fx.player.format.PlaybackParser;
import studio.fx.player.format.Transform;
import studio.fx.player.runtime.Anchor;
import studio.fx.player.runtime.AnchorPose;
import studio.fx.player.runtime.EffectInstance;
import studio.fx.player.runtime.FxBackend;
import studio.fx.player.runtime.EndReason;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class EmbeddedFxTest {
    private final UUID first = UUID.randomUUID(), second = UUID.randomUUID();
    private final Backend backend = new Backend();
    private final Source source = new Source();
    private long tick;
    private EmbeddedFx fx;
    private Playback moving, fixed;

    @BeforeEach
    void prepare() throws Exception {
        var json = PlaybackFixtures.minimal();
        moving = PlaybackParser.parseOrThrow(json);
        fixed = PlaybackParser.parseOrThrow(json.replace("\"caster\"", "\"fixed\""));
        fx = player(2, 1, 2);
    }

    private EmbeddedFx player(int instances, int perAnchor, int displays) {
        var logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        return new EmbeddedFx(backend, logger, () -> tick, id -> source, instances, perAnchor, displays);
    }

    private void step() {
        tick++;
        fx.tick();
    }

    private void assertLive(int count) {
        assertEquals(count, fx.size());
        assertEquals(count, fx.reservedDisplays());
        assertEquals(count, backend.live.size());
    }

    @Test
    void fixedAndMovingAnchorsShareLimitsAndDetachByUuid() {
        assertTrue(fx.play(fixed, first));
        assertFalse(fx.play(moving, first));
        assertLive(1);
        assertTrue(fx.play(moving, second));
        assertFalse(fx.play(fixed, UUID.randomUUID()));
        assertLive(2);
        source.pose = new AnchorPose("world", 4, 1, 0, 90);
        fx.tick();
        assertEquals(0, backend.moves);
        step();
        assertEquals(1, backend.moves);
        fx.detach(first);
        assertLive(1);
        source.pose = null;
        step();
        assertLive(0);
        assertEquals(2, fx.skipped());
    }

    @Test
    void displayBudgetReturnsOnCompletionAndIsReservedBeforeSpawn() {
        fx = player(4, 4, 1);
        backend.onSpawn = () -> {
            assertEquals(1, fx.reservedDisplays());
            assertFalse(fx.play(moving, second));
            fx.tick();
        };
        assertTrue(fx.play(moving, first));
        assertFalse(fx.play(fixed, second));
        assertLive(1);
        for (int i = 0; i < moving.durationTicks(); i++) step();
        assertLive(0);
        assertEquals(2, fx.skipped());
        backend.onSpawn = () -> {};
        assertTrue(fx.play(fixed, second));
        fx.close();
        fx.close();
        assertLive(0);
        assertFalse(fx.play(moving, first));
    }

    @Test
    void futureSpawnsCountAgainstTheBudgetBeforeTickZero() throws Exception {
        var json = JsonParser.parseString(PlaybackFixtures.minimal()).getAsJsonObject();
        var entities = json.getAsJsonArray("entities");
        var extra = entities.get(0).getAsJsonObject().deepCopy();
        extra.addProperty("id", "later");
        entities.add(extra);
        var timeline = json.getAsJsonArray("timeline");
        var spawn = timeline.get(0).getAsJsonObject().getAsJsonArray("ops").get(0).getAsJsonObject().deepCopy();
        spawn.addProperty("entity", "later");
        var ops = timeline.get(1).getAsJsonObject().getAsJsonArray("ops");
        ops.add(ops.set(0, spawn));
        var last = timeline.get(3).getAsJsonObject().getAsJsonArray("ops");
        var despawn = last.get(0).getAsJsonObject().deepCopy();
        despawn.addProperty("entity", "later");
        last.add(despawn);
        var two = PlaybackParser.parseOrThrow(json.toString());

        assertTrue(fx.play(two, first));
        assertEquals(1, backend.live.size());
        assertEquals(2, fx.reservedDisplays());
        assertFalse(fx.play(moving, second));
        step();
        assertEquals(2, backend.live.size());
        fx.close();
        assertLive(0);
    }

    @Test
    void instanceLimitRollsBackTheUnclaimedReservation() {
        fx = player(1, 2, 3);
        assertTrue(fx.play(moving, first));
        assertFalse(fx.play(moving, second));
        assertLive(1);
        fx.detach(first);
        assertTrue(fx.play(moving, second));
        assertLive(1);
        fx.close();
        assertLive(0);
    }

    @Test
    void invalidAnchorAndTickZeroBackendFailureDoNotLeakOrDoubleRelease() {
        source.pose = null;
        assertFalse(fx.play(fixed, first));
        assertFalse(fx.play(moving, first));
        assertLive(0);
        source.pose = new AnchorPose("world", 0, 0, 0, 0);
        backend.onSound = () -> { throw new IllegalStateException("audio failed after spawn"); };
        assertFalse(fx.play(moving, first));
        assertLive(0);
        assertEquals(3, fx.skipped());
        backend.onSound = () -> {};
        assertTrue(fx.play(moving, first));
        assertLive(1);
    }

    @Test
    void closeDuringSpawnAlsoRemovesTheNotYetReturnedHandle() {
        assertTrue(fx.play(fixed, first));
        backend.onSpawn = fx::close;
        assertFalse(fx.play(moving, second));
        assertLive(0);
        assertEquals(2, backend.removals);
        step();
        assertLive(0);
    }

    @Test
    void detachDuringSpawnAndNestedDetachDuringRemovalAreDrained() {
        assertTrue(fx.play(moving, first));
        backend.onSpawn = () -> fx.detach(second);
        backend.onRemove = () -> fx.detach(first);
        assertFalse(fx.play(fixed, second));
        assertLive(0);
        assertEquals(2, backend.removals);
    }

    @Test
    void closeDuringMotionSuppressesTheNextInstance() {
        assertTrue(fx.play(moving, first));
        assertTrue(fx.play(moving, second));
        source.pose = new AnchorPose("world", 1, 0, 0, 0);
        backend.onMove = fx::close;
        step();
        assertEquals(1, backend.moves);
        assertLive(0);
    }

    @Test
    void stopTargetsOneInstanceAndImmediatelyReturnsItsDisplayBudget() {
        fx = player(3, 3, 2);
        UUID one = fx.start(moving, first, true);
        UUID two = fx.start(fixed, first, false);
        assertNotNull(one);
        assertNotNull(two);
        assertNotEquals(one, two);
        assertNull(fx.start(moving, second, true));
        assertFalse(fx.stop(null));
        assertFalse(fx.stop(first));
        assertTrue(fx.stop(one));
        assertFalse(fx.active(one));
        assertFalse(fx.stop(one));
        assertTrue(fx.active(two));
        assertLive(1);
        var replacement = fx.start(moving, first, true);
        assertTrue(fx.active(replacement));
        assertLive(2);
        fx.detach(first);
        assertLive(0);
        assertFalse(fx.stop(two));
        assertFalse(fx.active(replacement));
        assertEquals(1, fx.skipped());
    }

    @Test
    void holdRetainsLastFrameOnlyUntilPlaybackTimeout() throws Exception {
        var json = JsonParser.parseString(PlaybackFixtures.minimal()).getAsJsonObject();
        json.getAsJsonArray("timeline").remove(3); // No explicit despawn in the final frame.
        var held = PlaybackParser.parseOrThrow(json.toString());
        var id = fx.start(held, first, true);
        var instance = backend.spawning;
        for (int i = 0; i < held.timeoutTicks(); i++) step();
        assertEquals(EffectInstance.Phase.HOLDING, instance.phase());
        assertTrue(fx.active(id));
        assertLive(1);
        step();
        assertEquals(EndReason.TIMEOUT, instance.endReason());
        assertFalse(fx.active(id));
        assertFalse(fx.stop(id));
        assertLive(0);
        assertTrue(fx.play(moving, first));
    }

    @Test
    void immediateCompletionStillReturnsAnAcceptedIdAndReleasesBudgetOnce() {
        var zero = new Playback(moving.id(), moving.version(), moving.namespace(), moving.minecraft(),
                moving.resourcePackFormat(), moving.packSha1(), moving.packSha256(), 0, moving.timeoutTicks(),
                false, false, moving.models(), moving.entities(), moving.omitted(), moving.approximated(),
                Map.of(0, moving.timeline().get(0)), moving.timeline().get(0).size());
        var id = fx.start(zero, first, false);
        assertNotNull(id);
        assertFalse(fx.active(id));
        assertFalse(fx.stop(id));
        assertTrue(fx.play(zero, first));
        assertLive(0);
        assertEquals(2, backend.removals);
        assertEquals(0, fx.skipped());
    }

    @Test
    void stopInsideSpawnWaitsForTheNewHandleAndRejectsRepeatedRequests() {
        backend.onSpawn = () -> {
            UUID id = backend.spawning.id();
            assertTrue(fx.active(id));
            assertTrue(fx.stop(id));
            assertFalse(fx.stop(id));
            assertFalse(fx.active(id));
            assertLive(1);
        };
        assertNull(fx.start(moving, first, true));
        assertEquals(EndReason.STOPPED, backend.spawning.endReason());
        assertLive(0);
        assertEquals(1, backend.removals);
        assertEquals(1, fx.skipped());
    }

    @Test
    void stoppingAPeerDuringMotionSuppressesItsUpdateButKeepsTheCaller() {
        fx = player(2, 2, 2);
        var one = fx.start(moving, first, true);
        var two = fx.start(moving, first, true);
        var peer = backend.spawning;
        backend.onMove = () -> assertTrue(fx.stop(two));
        source.pose = new AnchorPose("world", 1, 0, 0, 0);
        step();
        assertEquals(1, backend.moves);
        assertEquals(EndReason.STOPPED, peer.endReason());
        assertTrue(fx.active(one));
        assertFalse(fx.active(two));
        assertLive(1);
        fx.close();
        assertFalse(fx.active(one));
        assertFalse(fx.stop(one));
        assertNull(fx.start(moving, first, true));
        assertLive(0);
    }

    @Test
    void removalCallbacksMayQueueOtherStopsAndDetachWithoutDoubleCleanup() {
        fx = player(3, 2, 3);
        var one = fx.start(moving, first, true);
        var two = fx.start(moving, first, true);
        var three = fx.start(fixed, second, false);
        backend.onRemove = () -> {
            if (backend.removals == 1) {
                assertFalse(fx.stop(one));
                assertTrue(fx.stop(two));
                assertFalse(fx.stop(two));
                fx.detach(second);
                assertFalse(fx.stop(three));
            }
        };
        assertTrue(fx.stop(one));
        assertEquals(3, backend.removals);
        assertLive(0);
        assertFalse(fx.active(two));
        assertFalse(fx.active(three));
    }

    private static final class Source implements Anchor {
        AnchorPose pose = new AnchorPose("world", 0, 0, 0, 0);

        public AnchorPose pose() { return pose; }
        public boolean moves() { return true; }
        public String key() { return null; }
    }

    private static final class Backend implements FxBackend {
        final Set<Handle> live = new HashSet<>();
        int moves, removals;
        EffectInstance spawning;
        Runnable onSpawn = () -> {}, onRemove = () -> {}, onSound = () -> {}, onMove = () -> {};

        public Handle spawn(EffectInstance owner, Playback.EntitySpec spec, String model, Transform initial,
                            AnchorPose pose, boolean followYaw) {
            var handle = new Handle() {};
            live.add(handle);
            spawning = owner;
            onSpawn.run();
            return handle;
        }

        public void setModel(Handle h, String model) {}
        public void setTransform(Handle h, Transform target, int duration) {}
        public void moveTo(Handle h, AnchorPose pose, boolean followYaw) {
            moves++;
            onMove.run();
        }
        public boolean isAlive(Handle h) { return live.contains(h); }
        public void remove(Handle h) {
            assertTrue(live.remove(h));
            removals++;
            onRemove.run();
        }
        public void particle(AnchorPose pose, Op.Particle op, double[] world) {}
        public void sound(AnchorPose pose, Op.Sound op, double[] world) { onSound.run(); }
    }
}
