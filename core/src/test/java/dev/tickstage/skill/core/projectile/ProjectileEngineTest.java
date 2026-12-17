package dev.tickstage.skill.core.projectile;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ProjectileEngineTest {
    private static final Vec3 START = new Vec3(0, 0, 0);
    private static final Vec3 EAST = new Vec3(1, 0, 0);
    private static final UUID OWNER = UUID.randomUUID(), A = UUID.randomUUID(), B = UUID.randomUUID();
    private static final ProjectileSpec FAST = new ProjectileSpec(200, 32, 20, 0, 0.25, 2);
    private final List<UUID> hits = new ArrayList<>();
    private final List<Vec3> trail = new ArrayList<>();
    private final List<RuntimeException> errors = new ArrayList<>();
    private Vec3 aim;
    private boolean active = true;

    private class World implements ProjectileWorld {
        public boolean active(UUID actor) { return active; }
        public Optional<Vec3> position(UUID actor) { return Optional.ofNullable(aim); }
        public Optional<Collision> trace(UUID owner, Vec3 from, Vec3 to, double radius, Set<UUID> excluded) {
            return Optional.empty();
        }
        public void trail(UUID owner, Vec3 from, Vec3 to) { trail.add(to); }
        public void onProjectileError(UUID owner, long id, RuntimeException error) { errors.add(error); }
    }

    @Test
    void closedSegmentIntersectionHandlesClippingParallelEdgesAndZeroLength() {
        var box = new Aabb(new Vec3(2, 0, 0), new Vec3(3, 1, 1));
        assertEquals(0.2, box.intersect(START, EAST.multiply(10)).orElseThrow());
        assertEquals(0.7, box.intersect(EAST.multiply(10), START).orElseThrow());
        assertEquals(1, box.intersect(START, box.min()).orElseThrow());
        assertEquals(0, box.intersect(box.max(), box.max()).orElseThrow());
        assertTrue(box.intersect(START, EAST).isEmpty());
        assertTrue(box.intersect(START, new Vec3(4, 4, 0)).isEmpty());
        assertTrue(box.intersect(START, new Vec3(4, 0, -0.01)).isEmpty());
        assertEquals(0.25, box.expand(1).intersect(START, EAST.multiply(4)).orElseThrow());
    }

    @Test
    void speedRangeAndLifetimeBoundMovement() {
        var engine = new ProjectileEngine(new World());
        var spec = new ProjectileSpec(30, 2, 30, 0, 0, 0);
        var id = engine.launch(OWNER, null, START, EAST.multiply(99), spec, (o, a) -> fail());
        engine.tick();
        assertEquals(EAST.multiply(1.5), engine.state(id).orElseThrow().position());
        engine.tick();
        assertEquals(EAST.multiply(2), trail.getLast());
        assertEquals(0, engine.size());
        engine.launch(OWNER, null, START, EAST, new ProjectileSpec(20, 64, 1, 0, 0, 0), (o, a) -> fail());
        engine.tick();
        assertEquals(EAST, trail.getLast());
        assertEquals(0, engine.size());
        engine.launch(OWNER, null, START, EAST, new ProjectileSpec(2, 1, 20, 0, 0, 0), (o, a) -> fail());
        for (int i = 0; i < 10; i++) engine.tick();
        assertEquals(0, engine.size());
    }

    @Test
    void trackingTurnsInThreeDimensionsAndKeepsHeadingWhenTargetIsLost() {
        var engine = new ProjectileEngine(new World());
        var spec = new ProjectileSpec(20, 64, 20, 30, 0, 0);
        aim = new Vec3(0, 2, 2);
        long id = engine.launch(OWNER, A, START, EAST, spec, (o, a) -> fail());
        engine.tick();
        var state = engine.state(id).orElseThrow();
        assertEquals(Math.cos(Math.PI / 6), state.direction().x(), 1e-12);
        assertEquals(state.direction().y(), state.direction().z(), 1e-12);
        assertTrue(state.direction().y() > 0);
        aim = null;
        engine.tick();
        assertEquals(state.direction(), engine.state(id).orElseThrow().direction());
        assertEquals(Math.sqrt(0.5), EAST.turnTowards(EAST.multiply(-1), 45).x(), 1e-12);
        assertEquals(EAST, EAST.turnTowards(START, 30));
        assertEquals(EAST, EAST.turnTowards(EAST, 30));
    }

    @Test
    void piercingRetestsTheRemainingSegmentAndTerrainStopsTheFlight() {
        var engine = new ProjectileEngine(new World() {
            public Optional<Collision> trace(UUID owner, Vec3 from, Vec3 to, double radius, Set<UUID> excluded) {
                assertEquals(0.25, radius);
                assertEquals(EAST.multiply(10), to);
                assertTrue(excluded.contains(owner));
                if (!excluded.contains(A)) return Optional.of(Collision.hit(0.2, A));
                if (!excluded.contains(B)) return Optional.of(Collision.hit(0, B));
                return Optional.of(Collision.block(0.5));
            }
        });
        engine.launch(OWNER, null, START, EAST, FAST, (o, a) -> hits.add(a));
        engine.tick();
        assertEquals(List.of(A, B), hits);
        assertEquals(List.of(EAST.multiply(2), EAST.multiply(2), EAST.multiply(6)), trail);
        assertEquals(0, engine.size());
    }

    private class ContactWorld extends World {
        public Optional<Collision> trace(UUID owner, Vec3 from, Vec3 to, double radius, Set<UUID> excluded) {
            return Optional.of(Collision.hit(0.5, owner.equals(OWNER) ? A : OWNER));
        }
    }

    @Test
    void reflectionDuringContactTransfersOwnershipAndInvalidatesRemainingMotion() {
        var engine = new ProjectileEngine(new ContactWorld());
        long[] id = new long[1];
        id[0] = engine.launch(OWNER, A, START, EAST, new ProjectileSpec(200, 32, 20, 0, 0, 0), (o, a) -> {
            hits.add(o);
            if (a.equals(A)) assertTrue(engine.reflect(id[0], A, EAST.multiply(-1)));
        });
        engine.tick();
        engine.forget(OWNER);
        var state = engine.state(id[0]).orElseThrow();
        assertEquals(OWNER, state.target());
        assertEquals(A, state.owner());
        assertEquals(5, state.distance());
        assertEquals(1, state.ageTicks());
        engine.tick();
        assertEquals(START, trail.getLast());
        assertEquals(List.of(OWNER, A), hits);
        assertEquals(0, engine.size());
    }

    @Test
    void closingFromTrailSuppressesPendingHitsAndPeers() {
        ProjectileEngine[] ref = new ProjectileEngine[1];
        var engine = ref[0] = new ProjectileEngine(new ContactWorld() {
            public void trail(UUID owner, Vec3 from, Vec3 to) {
                super.trail(owner, from, to);
                ref[0].close();
            }
        });
        for (int i = 0; i < 2; i++) engine.launch(OWNER, A, START, EAST, FAST, (o, a) -> fail());
        engine.tick();
        assertEquals(1, trail.size());
        assertEquals(0, engine.size());
        assertThrows(IllegalStateException.class, () -> engine.launch(OWNER, A, START, EAST, FAST, (o, a) -> fail()));
    }

    @Test
    void cancellationAndLaunchDuringHitAreSafeAndDoNotReenter() {
        var engine = new ProjectileEngine(new ContactWorld());
        engine.launch(OWNER, A, START, EAST, FAST, (o, a) -> {
            engine.forget(o);
            engine.launch(A, OWNER, START, EAST, FAST, (x, y) -> fail());
            engine.tick();
        });
        engine.launch(OWNER, A, START, EAST, FAST, (o, a) -> fail());
        engine.tick();
        assertEquals(1, engine.size());
        active = false;
        engine.tick();
        assertEquals(0, engine.size());
        assertEquals(1, trail.size());
    }

    @Test
    void brokenVisualsAndHitHandlersCannotAbortPeersOrRepeatHits() {
        var engine = new ProjectileEngine(new ContactWorld() {
            public void trail(UUID owner, Vec3 from, Vec3 to) { throw new IllegalStateException(); }
        });
        engine.launch(OWNER, A, START, EAST, FAST, (o, a) -> { throw new IllegalStateException(); });
        engine.launch(OWNER, A, START, EAST, FAST, (o, a) -> hits.add(a));
        engine.tick();
        assertEquals(List.of(A), hits);
        assertEquals(0, engine.size());
        assertFalse(errors.isEmpty());
    }

    @Test
    void invalidInputsAreRejectedBeforeMotion() {
        var engine = new ProjectileEngine(new World());
        assertThrows(IllegalArgumentException.class, () -> new Vec3(0, Double.NaN, 0));
        assertThrows(IllegalArgumentException.class, () -> Collision.block(1.01));
        assertThrows(IllegalArgumentException.class, () -> new ProjectileSpec(20, 32, 1, Double.NaN, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> engine.launch(OWNER, A, START, START, FAST, (o, a) -> fail()));
        assertEquals(0, engine.size());
    }
}
