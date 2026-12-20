package dev.tickstage.skill.core.motion;

import dev.tickstage.skill.core.geometry.AreaShape;
import dev.tickstage.skill.core.projectile.Vec3;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

import static dev.tickstage.skill.core.motion.MotionSpec.Easing.*;
import static dev.tickstage.skill.core.motion.MotionSpec.Kind.*;
import static org.junit.jupiter.api.Assertions.*;

class MotionEngineTest implements MotionWorld {
    private static final UUID A = new UUID(0, 1), B = new UUID(0, 2), C = new UUID(0, 3);
    private static final MotionSpec PUSH = new MotionSpec(KNOCKBACK, 4, 4, LINEAR);
    private static final MotionSpec DASH_FOUR = new MotionSpec(DASH, 4, 4, LINEAR);
    private final Map<UUID, Vec3> points = new HashMap<>(Map.of(
            A, new Vec3(0, 1, 0), B, new Vec3(6, 2, 0), C, new Vec3(0, 0, -3)));
    private final MotionEngine engine = new MotionEngine(this);
    private UUID world = new UUID(1, 0);
    private double clearance;
    private int attempts;
    private int errors;
    private boolean allowed = true;
    private Predicate<UUID> moveAllowed = id -> true;
    private Runnable onFrame = () -> {};
    private Runnable onDashWorld = () -> {};
    private static final Vec3 EAST = new Vec3(1, 0, 0);

    @Override public Optional<UUID> dashWorld(UUID actor) {
        onDashWorld.run();
        return allowed && points.containsKey(actor) ? Optional.of(world) : Optional.empty();
    }

    @Override public Optional<Frame> frame(UUID caster, UUID target, MotionSpec.Kind kind) {
        onFrame.run();
        return allowed ? Optional.of(new Frame(world, points.get(caster), points.get(target), clearance)) : Optional.empty();
    }

    @Override public boolean move(UUID mover, UUID expected, Vec3 delta) {
        assertEquals(world, expected);
        attempts++;
        if (!moveAllowed.test(mover)) return false;
        points.put(mover, points.get(mover).add(delta));
        return true;
    }

    @Override public void onMotionError(UUID caster, RuntimeException error) {
        errors++;
        throw new IllegalStateException("broken diagnostic");
    }

    private void ticks(int count) {
        for (int i = 0; i < count; i++) engine.tick();
    }

    @Test void castCleanupLeavesOtherOwnersAndReplacementTracksIntact() {
        assertTrue(engine.start(A, B, PUSH, "first", 11));
        assertTrue(engine.startDash(A, EAST, DASH_FOUR, "first", 11));
        assertEquals(2, engine.countCast(A, 11));
        assertTrue(engine.start(C, B, PUSH, "other", 12));
        assertEquals(1, engine.clearSource(A, 11));
        assertEquals(0, engine.clearSource(A, 0));
        assertEquals(1, engine.countCast(C, 12));
        assertEquals(1, engine.clearSource(C, 0));
        assertEquals(0, engine.size());
    }

    @Test void aimedDashKeepsItsLaunchHeadingAndUsesTheFullHorizontalDistance() {
        onFrame = () -> fail("Untargeted dash must not request a target frame");
        clearance = 99;
        var direction = new Vec3(3, 20, -4);
        assertTrue(engine.canDash(A, direction));
        assertEquals(0, engine.size());
        assertTrue(engine.startDash(A, direction, new MotionSpec(DASH, 5, 4, EASE_OUT)));
        assertEquals(0, attempts);
        engine.tick();
        assertEquals(3 * 0.4375, points.get(A).x(), 1e-10);
        assertEquals(-4 * 0.4375, points.get(A).z(), 1e-10);
        assertTrue(engine.canDash(A, EAST));
        engine.forget(B);
        ticks(3);
        assertEquals(3, points.get(A).x(), 1e-10);
        assertEquals(-4, points.get(A).z(), 1e-10);
        assertEquals(1, points.get(A).y());
        assertEquals(4, attempts);
        assertEquals(0, engine.size());
    }

    @Test void aimedDashRejectsVerticalDirectionsAndUnsupportedRequests() {
        onDashWorld = () -> fail("Invalid input must be rejected before checking the actor");
        for (var direction : new Vec3[]{null, new Vec3(0, 1, 0), new Vec3(0, -2, 1e-9), new Vec3(1e-8, 1, 0)}) {
            assertFalse(engine.canDash(A, direction));
            assertFalse(engine.startDash(A, direction, DASH_FOUR));
        }
        assertFalse(engine.startDash(A, EAST, PUSH));
        assertFalse(engine.startDash(A, EAST, new MotionSpec(PULL, 3, 1, LINEAR)));
        onDashWorld = () -> {};
        assertTrue(engine.canDash(A, new Vec3(Math.nextUp(1e-8), 1, 0)));
        assertFalse(engine.canDash(new UUID(0, 4), EAST));
        var unsupported = new MotionEngine(MotionWorld.NONE);
        assertFalse(unsupported.canDash(A, EAST));
        assertFalse(unsupported.startDash(A, EAST, DASH_FOUR));
        assertEquals(0, engine.size());
    }

    @Test void targetedAndAimedMotionsReplaceEachOtherOnlyAfterValidation() {
        assertTrue(engine.start(A, B, PUSH));
        allowed = false;
        assertFalse(engine.startDash(B, EAST, DASH_FOUR));
        allowed = true;
        engine.tick();
        assertEquals(7, points.get(B).x());
        assertTrue(engine.startDash(B, new Vec3(0, 1, 1), DASH_FOUR));
        assertEquals(1, engine.size());
        engine.tick();
        assertEquals(new Vec3(7, 2, 1), points.get(B));
        assertTrue(engine.start(A, B, PUSH));
        assertEquals(1, engine.size());
        engine.forget(A);
        assertEquals(0, engine.size());
    }

    @Test void aimedDashRevalidatesWorldAndStopsOnLostEligibilityOrCollision() {
        assertTrue(engine.startDash(A, EAST, DASH_FOUR));
        world = new UUID(2, 1);
        engine.tick();
        assertEquals(0, engine.size());
        assertTrue(engine.startDash(A, EAST, DASH_FOUR));
        allowed = false;
        engine.tick();
        assertEquals(0, engine.size());
        assertEquals(0, attempts);
        allowed = true;
        moveAllowed = id -> false;
        assertTrue(engine.startDash(A, EAST, DASH_FOUR));
        ticks(5);
        assertEquals(1, attempts);
        assertEquals(0, engine.size());
        assertEquals(new Vec3(0, 1, 0), points.get(A));
    }

    @Test void reentrantCancellationAndReplacementDoNotMoveStaleDashTracks() {
        onDashWorld = () -> {
            assertFalse(engine.canDash(A, EAST));
            assertFalse(engine.startDash(A, EAST, DASH_FOUR));
            engine.forget(A);
        };
        assertFalse(engine.startDash(A, EAST, DASH_FOUR));
        onDashWorld = () -> {};
        assertTrue(engine.startDash(A, EAST, DASH_FOUR));
        onDashWorld = () -> {
            engine.tick();
            onDashWorld = () -> {};
            assertTrue(engine.startDash(A, new Vec3(0, 0, 1), DASH_FOUR));
        };
        engine.tick();
        assertEquals(0, attempts);
        assertEquals(1, engine.size());
        engine.tick();
        assertEquals(new Vec3(0, 1, 1), points.get(A));
        onDashWorld = () -> assertTrue(engine.stop(A));
        engine.tick();
        assertEquals(1, attempts);
        assertEquals(0, engine.size());
    }

    @Test void aimedDashFailuresAreReportedWithoutInterruptingOtherActors() {
        onDashWorld = () -> { throw new IllegalStateException("world unavailable"); };
        assertFalse(engine.canDash(A, EAST));
        assertFalse(engine.startDash(A, EAST, DASH_FOUR));
        assertEquals(2, errors);
        var failWorld = onDashWorld;
        onDashWorld = () -> {};
        engine.startDash(A, EAST, DASH_FOUR);
        engine.start(A, B, PUSH);
        onDashWorld = failWorld;
        ticks(4);
        assertEquals(3, errors);
        assertEquals(10, points.get(B).x());
        assertEquals(0, engine.size());
        onDashWorld = engine::close;
        assertFalse(engine.startDash(A, EAST, DASH_FOUR));
        assertFalse(engine.canDash(A, EAST));
        assertEquals(0, engine.size());
    }

    @Test void easingIntegratesToExactDistanceAndKeepsHeight() {
        for (var easing : MotionSpec.Easing.values()) {
            points.put(B, new Vec3(3, 12, 4));
            assertTrue(engine.start(A, B, new MotionSpec(KNOCKBACK, 5, 4, easing)));
            assertEquals(3, points.get(B).x());
            engine.tick();
            double fraction = switch (easing) {
                case LINEAR -> .25;
                case EASE_IN -> .0625;
                case EASE_OUT -> .4375;
                case EASE_IN_OUT -> .15625;
            };
            assertEquals(3 + 3 * fraction, points.get(B).x(), 1e-10);
            ticks(3);
            assertEquals(0, engine.size());
            assertEquals(6, points.get(B).x(), 1e-10);
            assertEquals(8, points.get(B).z(), 1e-10);
            assertEquals(12, points.get(B).y());
            assertEquals(new Vec3(0, 1, 0), points.get(A));
        }
    }

    @Test void dashAndPullStopAtClearanceEvenIfCounterpartMovesCloser() {
        clearance = 1;
        engine.start(A, B, new MotionSpec(PULL, 20, 2, LINEAR));
        ticks(2);
        assertEquals(new Vec3(1, 2, 0), points.get(B));
        assertFalse(engine.start(A, B, DASH_FOUR));
        points.put(B, new Vec3(10, 2, 0));
        engine.start(A, B, DASH_FOUR);
        engine.tick();
        points.put(B, new Vec3(2.5, 2, 0));
        engine.tick();
        assertEquals(new Vec3(1.5, 1, 0), points.get(A));
        assertEquals(0, engine.size());
    }

    @Test void longDashRetainsHorizontalAimForFollowingSector() {
        clearance = 0.6;
        engine.start(A, B, new MotionSpec(DASH, 15, 4, EASE_OUT));
        ticks(4);
        var from = points.get(A);
        var target = points.get(B);
        var heading = target.subtract(from);
        assertEquals(0.6, heading.x(), 1e-10);
        assertTrue(new AreaShape.Sector(3, 4, 60).contains(from, heading, target));
        assertEquals(0, engine.size());
    }

    @Test void invalidReplacementKeepsTheSingleActiveTrack() {
        assertTrue(engine.start(A, B, PUSH));
        assertTrue(engine.start(A, B, new MotionSpec(PULL, 2, 2, LINEAR)));
        allowed = false;
        assertFalse(engine.start(A, B, PUSH));
        allowed = true;
        assertEquals(1, engine.size());
        ticks(2);
        assertEquals(4, points.get(B).x());
        assertEquals(2, attempts);
    }

    @Test void collisionOrCancelledTeleportStopsWithoutRetry() {
        moveAllowed = id -> false;
        engine.start(A, B, PUSH);
        ticks(6);
        assertEquals(1, attempts);
        assertEquals(6, points.get(B).x());
        assertEquals(0, engine.size());
    }

    @Test void changedWorldAndRevokedPermissionPreventMovement() {
        engine.start(A, B, PUSH);
        world = new UUID(2, 0);
        engine.tick();
        assertEquals(0, engine.size());
        engine.start(A, B, DASH_FOUR);
        allowed = false;
        engine.tick();
        assertEquals(0, engine.size());
        assertEquals(0, attempts);
    }

    @Test void forgetHandlesBothEndpointsAndStopOnlyTheMover() {
        engine.start(A, B, PUSH);
        engine.start(A, C, PUSH);
        assertFalse(engine.stop(A));
        assertTrue(engine.stop(B));
        assertEquals(1, engine.size());
        engine.forget(C);
        assertEquals(0, engine.size());
        engine.start(A, B, DASH_FOUR);
        engine.start(A, C, PUSH);
        engine.forget(A);
        assertEquals(0, engine.size());
    }

    @Test void removingBothRolesKeepsUnrelatedReplacementsAndClearsTheIndex() throws Exception {
        var field = MotionEngine.class.getDeclaredField("byCounterpart");
        field.setAccessible(true);
        var others = ((Map<?, ?>) field.get(engine)).keySet();
        UUID d = new UUID(0, 4), e = new UUID(0, 5);
        points.put(d, new Vec3(5, 0, 5));
        points.put(e, new Vec3(-4, 0, 1));
        assertTrue(engine.start(A, B, PUSH));
        assertTrue(engine.start(C, A, DASH_FOUR));
        assertTrue(engine.start(A, d, PUSH));
        assertTrue(engine.start(A, e, DASH_FOUR));
        assertEquals(Set.of(A, e), others);
        assertTrue(engine.start(B, C, PUSH));
        assertTrue(engine.stop(B));
        engine.forget(A);
        assertEquals(1, engine.size());
        assertEquals(Set.of(B), others);
        ticks(4);
        assertEquals(4, attempts);
        assertEquals(0, engine.size());
        assertTrue(others.isEmpty());
        assertTrue(engine.startDash(A, EAST, DASH_FOUR));
        assertTrue(others.isEmpty());
        assertTrue(engine.start(A, B, DASH_FOUR));
        allowed = false;
        engine.tick();
        assertTrue(others.isEmpty());
        allowed = true;
        assertTrue(engine.start(A, B, PUSH));
        engine.close();
        assertTrue(others.isEmpty());
    }

    @Test void reentrantReplacementAndForgetSkipPeersAndKeepTheNewCounterpart() {
        assertTrue(engine.start(A, B, PUSH));
        assertTrue(engine.start(A, C, PUSH));
        moveAllowed = mover -> {
            assertEquals(B, mover);
            assertTrue(engine.start(C, B, PUSH));
            engine.forget(A);
            throw new IllegalStateException("old teleport failed");
        };
        engine.tick();
        assertEquals(1, attempts);
        assertEquals(1, errors);
        assertEquals(1, engine.size());
        engine.forget(C);
        assertEquals(0, engine.size());
    }

    @Test void callbackReplacementIsNotRemovedOrAdvancedByStaleTrack() {
        engine.start(A, B, PUSH);
        moveAllowed = id -> {
            engine.tick();
            assertTrue(engine.start(A, B, new MotionSpec(PULL, 2, 1, LINEAR)));
            return false;
        };
        engine.tick();
        assertEquals(1, attempts);
        assertEquals(1, engine.size());
        moveAllowed = id -> true;
        engine.tick();
        assertEquals(4, points.get(B).x());
        assertEquals(0, engine.size());
    }

    @Test void reentrantForgetAndClosePreventStaleStartsAndPendingMoves() {
        onFrame = () -> engine.forget(A);
        assertFalse(engine.start(A, B, PUSH));
        onFrame = () -> {};
        engine.start(A, B, PUSH);
        engine.start(A, C, PUSH);
        onFrame = engine::close;
        engine.tick();
        assertEquals(0, attempts);
        assertEquals(0, engine.size());
        assertFalse(engine.start(A, B, DASH_FOUR));
    }

    @Test void failuresDoNotInterruptOtherActors() {
        engine.start(A, B, PUSH);
        engine.start(A, C, PUSH);
        moveAllowed = id -> {
            if (id.equals(B)) throw new IllegalStateException("teleport error");
            return true;
        };
        ticks(4);
        assertEquals(1, errors);
        assertEquals(-7, points.get(C).z());
        assertEquals(0, engine.size());
    }

    @Test void validatesMotionParametersAndRejectsDegenerateDirections() {
        for (double distance : new double[]{-1, 0, 32.1, Double.NaN, Double.POSITIVE_INFINITY})
            assertThrows(IllegalArgumentException.class, () -> new MotionSpec(DASH, distance, 1, LINEAR));
        for (int duration : new int[]{0, 201})
            assertThrows(IllegalArgumentException.class, () -> new MotionSpec(DASH, 32, duration, EASE_IN));
        assertFalse(engine.start(A, A, PUSH));
        points.put(B, new Vec3(0, 8, 0));
        assertFalse(engine.start(A, B, PUSH));
        assertFalse(new MotionEngine(MotionWorld.NONE).start(A, B, PUSH));
        assertEquals(0, engine.size());
    }
}
