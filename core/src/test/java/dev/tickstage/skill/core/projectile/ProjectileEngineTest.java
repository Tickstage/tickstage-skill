package dev.tickstage.skill.core.projectile;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static dev.tickstage.skill.core.projectile.ProjectileEngine.Contact.*;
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

    @Test void unloadRetiresReflectedProgramButLeavesTheNewOwnersOtherShotsAlone() {
        var engine = new ProjectileEngine(new World());
        long id = engine.launch(OWNER, A, START, EAST, FAST, (o, a) -> fail(), 3, "a:fire");
        assertTrue(engine.reflect(id, A, EAST));
        long survivor = engine.launch(A, B, START, EAST, FAST, (o, a) -> fail(), 8, "b:fire");
        assertEquals(0, engine.clearCast(OWNER, 3));
        assertEquals(1, engine.clearSkills(Set.of("a:fire")));
        assertTrue(engine.state(id).isEmpty());
        assertTrue(engine.state(survivor).isPresent());
        assertEquals(1, engine.clearOwned(A));
        assertEquals(0, engine.size());
    }

    @Test void clearByCastUnlinksSiblingsEvenWhenCalledInsideHit() {
        var engine = new ProjectileEngine(new ContactWorld());
        engine.launch(OWNER, A, START, EAST, FAST, (source, target) -> {
            hits.add(target);
            assertEquals(2, engine.clearCast(OWNER, 33));
            assertEquals(0, engine.clearCast(OWNER, 33));
        }, 33);
        engine.launch(OWNER, A, START, EAST, FAST, (o, a) -> fail(), 33);
        engine.launch(OWNER, A, START, EAST, FAST, (o, a) -> hits.add(B), 34);
        assertEquals(2, engine.countCast(OWNER, 33));
        engine.tick();
        assertEquals(List.of(A, B), hits);
        assertEquals(0, engine.countCast(OWNER, 33));
        assertTrue(errors.isEmpty());
    }

    @Test void ownershipTransferSeversTheOldCastAndDoesNotAdoptAnUnrelatedCast() {
        var engine = new ProjectileEngine(new World());
        long reflected = engine.launch(OWNER, A, START, EAST, FAST, (o, a) -> fail(), 7);
        engine.launch(OWNER, B, START, EAST, FAST, (o, a) -> fail(), 7);
        engine.launch(A, OWNER, START, EAST, FAST, (o, a) -> fail(), 7);
        engine.launch(A, B, START, EAST, FAST, (o, a) -> fail());
        assertTrue(engine.reflect(reflected, A, EAST.multiply(-1)));
        assertEquals(1, engine.countCast(OWNER, 7));
        assertEquals(1, engine.countCast(A, 7));
        assertEquals(1, engine.clearCast(OWNER, 7));
        assertEquals(1, engine.clearCast(A, 7));
        assertEquals(0, engine.clearOwned(OWNER));
        assertEquals(0, engine.clearCast(A, 0));
        assertEquals(A, engine.state(reflected).orElseThrow().owner());
        assertEquals(2, engine.clearOwned(A));
        assertEquals(0, engine.size());
    }

    @Test void automaticReflectionAndNaturalExpiryUpdateCastCounts() {
        aim = START;
        var engine = new ProjectileEngine(new ContactWorld(), target -> REFLECT);
        long id = engine.launch(OWNER, A, START, EAST, FAST, (o, a) -> fail(), 9);
        engine.tick();
        assertEquals(A, engine.state(id).orElseThrow().owner());
        assertEquals(0, engine.countCast(OWNER, 9));
        assertEquals(0, engine.countCast(A, 9));
        assertEquals(1, engine.clearOwned(A));
        var shortFlight = new ProjectileEngine(new World());
        shortFlight.launch(OWNER, A, START, EAST, new ProjectileSpec(20, 10, 1, 0, 0, 0), (o, a) -> fail(), 9);
        shortFlight.tick();
        assertEquals(0, shortFlight.countCast(OWNER, 9));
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
    void traceCanCancelAPeerRedirectAnotherAndLaunchForNextTick() {
        class CallbackWorld extends World {
            final ProjectileEngine engine = new ProjectileEngine(this);
            long cancelled, redirected, launched;

            @Override public Optional<Collision> trace(UUID owner, Vec3 from, Vec3 to, double radius, Set<UUID> excluded) {
                if (owner.equals(OWNER)) {
                    assertTrue(engine.cancel(cancelled));
                    assertFalse(engine.cancel(cancelled));
                    assertTrue(engine.reflect(redirected, A, EAST.multiply(-1)));
                    engine.forget(OWNER);
                    launched = engine.launch(B, null, START, EAST, FAST, (o, a) -> fail());
                    engine.tick();
                    return Optional.of(Collision.hit(.5, B));
                }
                return Optional.empty();
            }
        }
        var world = new CallbackWorld();
        var engine = world.engine;
        engine.launch(OWNER, null, START, EAST, FAST, (o, a) -> fail());
        world.cancelled = engine.launch(B, null, START, EAST, FAST, (o, a) -> fail());
        world.redirected = engine.launch(OWNER, null, START, EAST, FAST, (o, a) -> fail());
        engine.tick();
        assertEquals(List.of(new Vec3(-10, 0, 0)), trail);
        assertEquals(2, engine.size());
        assertEquals(A, engine.state(world.redirected).orElseThrow().owner());
        assertEquals(0, engine.state(world.launched).orElseThrow().ageTicks());
        assertTrue(engine.state(world.cancelled).isEmpty());
        engine.tick();
        assertEquals(List.of(new Vec3(-10, 0, 0), new Vec3(-20, 0, 0), EAST.multiply(10)), trail);
    }

    @Test
    void ownerIndexSurvivesMiddleRemovalRedirectionAndOwnerReuse() throws ReflectiveOperationException {
        var engine = new ProjectileEngine(new World());
        var field = ProjectileEngine.class.getDeclaredField("byOwner");
        field.setAccessible(true);
        var owners = ((Map<?, ?>) field.get(engine)).keySet();
        long tail = engine.launch(OWNER, A, START, EAST, FAST, (o, a) -> fail());
        long middle = engine.launch(OWNER, A, START, EAST, FAST, (o, a) -> fail());
        long cancelled = engine.launch(OWNER, A, START, EAST, FAST, (o, a) -> fail());
        long head = engine.launch(OWNER, A, START, EAST, FAST, (o, a) -> fail());
        long peer = engine.launch(A, B, START, EAST, FAST, (o, a) -> fail());
        assertTrue(engine.cancel(cancelled));
        assertTrue(engine.reflect(middle, A, EAST));
        assertTrue(engine.reflect(head, A, EAST));
        assertTrue(engine.reflect(head, B, EAST));
        assertTrue(engine.reflect(peer, A, EAST));
        engine.forget(OWNER);
        assertTrue(engine.state(tail).isEmpty());
        assertEquals(Set.of(A, B), owners);
        assertEquals(3, engine.size());
        engine.forget(A);
        assertTrue(engine.state(middle).isEmpty());
        assertTrue(engine.state(peer).isEmpty());
        assertTrue(engine.state(head).isPresent());
        assertEquals(Set.of(B), owners);
        assertTrue(engine.reflect(head, OWNER, EAST));
        assertEquals(Set.of(OWNER), owners);
        active = false;
        engine.tick();
        assertEquals(0, engine.size());
        assertTrue(owners.isEmpty());
        engine.launch(B, null, START, EAST, FAST, (o, a) -> fail());
        engine.close();
        assertTrue(owners.isEmpty());
    }

    @Test
    void forgettingDuringHitDoesNotCancelNewFlightsForTheSameOwner() {
        var engine = new ProjectileEngine(new ContactWorld());
        var replacement = new long[1];
        engine.launch(OWNER, null, START, EAST, FAST, (owner, target) -> {
            engine.forget(owner);
            replacement[0] = engine.launch(owner, null, START, EAST, FAST, (o, a) -> fail());
        });
        engine.launch(OWNER, null, START, EAST, FAST, (o, a) -> fail());
        engine.tick();
        assertEquals(1, engine.size());
        assertEquals(0, engine.state(replacement[0]).orElseThrow().ageTicks());
        engine.forget(OWNER);
        assertEquals(0, engine.size());
    }

    @Test
    void snapshotIsReusedWithoutRetainingFlightsAfterGrowthShrinkAndExpiry() throws Exception {
        var engine = new ProjectileEngine(new World());
        var spec = new ProjectileSpec(20, 64, 2, 0, 0, 0);
        for (int i = 0; i < 256; i++) engine.launch(OWNER, null, START, EAST, spec, (o, a) -> fail());
        engine.tick();
        var buffer = snapshot(engine);
        for (Object slot : buffer) assertNull(slot);
        for (int i = 1; i < 256; i++) assertTrue(engine.cancel(i));
        engine.tick();
        assertEquals(0, engine.size());
        assertSame(buffer, snapshot(engine));
        for (Object slot : buffer) assertNull(slot);
        for (int i = 0; i < 512; i++) engine.launch(B, null, START, EAST, spec, (o, a) -> fail());
        engine.tick();
        engine.forget(B);
        assertEquals(0, engine.size());
        for (Object slot : snapshot(engine)) assertNull(slot);
        assertEquals(256 + 1 + 512, trail.size());
        engine.close();
        assertNull(snapshot(engine));
    }

    @Test
    void exceptionalExitClearsAllSlotsIncludingUnvisitedPeers() throws Exception {
        var engine = new ProjectileEngine(new World() {
            @Override public boolean active(UUID actor) { throw new AssertionError("abort"); }
        });
        for (int i = 0; i < 4; i++) engine.launch(OWNER, null, START, EAST, FAST, (o, a) -> fail());
        assertThrows(AssertionError.class, engine::tick);
        for (Object slot : snapshot(engine)) assertNull(slot);
        engine.close();
        engine.tick();
    }

    // Inspect the retained buffer deterministically instead of relying on GC timing.
    private static Object[] snapshot(ProjectileEngine engine) throws ReflectiveOperationException {
        var field = ProjectileEngine.class.getDeclaredField("snapshot");
        field.setAccessible(true);
        return (Object[]) field.get(engine);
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

    @Test
    void blockStopsBeforeHitEvenWithPierceAndTerrainNeverQueriesDefense() {
        var block = new ProjectileEngine(new ContactWorld(), actor -> {
            assertEquals(A, actor);
            return BLOCK;
        });
        block.launch(OWNER, A, START, EAST, FAST, (owner, actor) -> fail());
        block.tick();
        assertEquals(List.of(EAST.multiply(5)), trail);
        assertEquals(0, block.size());

        var wall = new ProjectileEngine(new World() {
            public Optional<Collision> trace(UUID owner, Vec3 from, Vec3 to, double radius, Set<UUID> excluded) {
                return Optional.of(Collision.block(0.2));
            }
        }, actor -> fail("Terrain is not a defender"));
        wall.launch(OWNER, A, START, EAST, FAST, (owner, actor) -> fail());
        wall.tick();
        assertEquals(EAST.multiply(2), trail.getLast());
        assertEquals(0, wall.size());
    }

    @Test
    void reflectionRedirectsAtContactAndPreservesPiercingHistoryAndRemainingHits() {
        var world = new World() {
            public Optional<Collision> trace(UUID owner, Vec3 from, Vec3 to, double radius, Set<UUID> excluded) {
                if (owner.equals(OWNER)) {
                    if (!excluded.contains(A)) return Optional.of(Collision.hit(0.2, A));
                    return Optional.of(Collision.hit(0.5, B));
                }
                assertEquals(B, owner);
                assertEquals(Set.of(B, A), excluded);
                return Optional.of(Collision.hit(0.5, OWNER));
            }
            public Optional<Vec3> position(UUID actor) {
                assertEquals(OWNER, actor);
                return Optional.of(new Vec3(3, 4, 0));
            }
        };
        var engine = new ProjectileEngine(world, actor -> actor.equals(B) ? REFLECT : HIT);
        long id = engine.launch(OWNER, A, START, EAST, new ProjectileSpec(200, 32, 20, 0, 0, 1),
                (owner, actor) -> {
                    hits.add(actor);
                    assertEquals(actor.equals(A) ? OWNER : B, owner);
                });
        engine.tick();
        assertEquals(List.of(A), hits);
        var reflected = engine.state(id).orElseThrow();
        assertEquals(B, reflected.owner());
        assertEquals(OWNER, reflected.target());
        assertEquals(new Vec3(-0.6, 0.8, 0), reflected.direction());
        assertEquals(EAST.multiply(6), reflected.position());
        assertEquals(6, reflected.distance());
        assertEquals(1, reflected.ageTicks());
        engine.forget(OWNER);
        engine.tick();
        assertEquals(List.of(A, OWNER), hits);
        assertEquals(new Vec3(3, 4, 0), trail.getLast());
        assertEquals(0, engine.size());
    }

    @Test
    void reflectionConsumesNoPierceSlotOnTheReturnTrip() {
        aim = START;
        var engine = new ProjectileEngine(new World() {
            public Optional<Collision> trace(UUID owner, Vec3 from, Vec3 to, double radius, Set<UUID> excluded) {
                if (owner.equals(OWNER)) return Optional.of(Collision.hit(0.5, A));
                return Optional.of(Collision.hit(0.25, excluded.contains(B) ? OWNER : B));
            }
        }, actor -> actor.equals(A) ? REFLECT : HIT);
        engine.launch(OWNER, A, START, EAST, new ProjectileSpec(200, 32, 20, 0, 0, 1), (owner, actor) -> {
            assertEquals(A, owner);
            hits.add(actor);
        });
        engine.tick();
        assertTrue(hits.isEmpty());
        engine.tick();
        assertEquals(List.of(B, OWNER), hits);
        assertEquals(0, engine.size());
    }

    @Test
    void secondDefensiveReflectionStopsWithoutAnotherBounce() {
        aim = START;
        var guards = new ArrayList<UUID>();
        var engine = new ProjectileEngine(new ContactWorld(), actor -> {
            guards.add(actor);
            return REFLECT;
        });
        engine.launch(OWNER, A, START, EAST, FAST, (owner, actor) -> fail());
        engine.tick();
        assertEquals(1, engine.size());
        engine.tick();
        engine.tick();
        assertEquals(List.of(A, OWNER), guards);
        assertEquals(List.of(EAST.multiply(5), START), trail);
        assertEquals(0, engine.size());
    }

    @Test
    void reflectionDoesNotResetRangeOrLifetime() {
        aim = START;
        for (var spec : List.of(new ProjectileSpec(200, 8, 8, 0, 0, 0),
                new ProjectileSpec(200, 32, 1, 0, 0, 0))) {
            trail.clear();
            var engine = new ProjectileEngine(new World() {
                public Optional<Collision> trace(UUID owner, Vec3 from, Vec3 to, double radius, Set<UUID> excluded) {
                    return owner.equals(OWNER) ? Optional.of(Collision.hit(0.75, A)) : Optional.empty();
                }
            }, actor -> REFLECT);
            engine.launch(OWNER, A, START, EAST, spec, (owner, actor) -> fail());
            engine.tick();
            engine.tick();
            assertEquals(0, engine.size());
            if (spec.lifetimeTicks() == 1) assertEquals(List.of(EAST.multiply(7.5)), trail);
            else assertEquals(List.of(EAST.multiply(6), EAST.multiply(4)), trail);
        }
    }

    @Test
    void missingInactiveOrCoincidentOwnerCannotReceiveAReflection() {
        for (Vec3 point : new Vec3[]{null, EAST.multiply(5), START}) {
            aim = point;
            active = true;
            var engine = new ProjectileEngine(new ContactWorld(), actor -> {
                if (point == START) active = false;
                return REFLECT;
            });
            engine.launch(OWNER, A, START, EAST, FAST, (owner, actor) -> fail());
            engine.tick();
            assertEquals(0, engine.size());
        }
        assertTrue(errors.isEmpty());
    }

    @Test
    void aDefenseCallbackCannotReviveCancelledFlightsOrOverrideAnExplicitRedirect() {
        ProjectileEngine[] ref = new ProjectileEngine[1];
        long[] id = new long[1];
        var engine = ref[0] = new ProjectileEngine(new ContactWorld(), actor -> {
            ref[0].tick();
            if (actor.equals(A)) assertTrue(ref[0].reflect(id[0], B, new Vec3(0, 1, 0)));
            else ref[0].cancel(id[0]);
            return actor.equals(A) ? BLOCK : HIT;
        });
        id[0] = engine.launch(OWNER, A, START, EAST, FAST, (owner, actor) -> fail());
        engine.tick();
        var redirected = engine.state(id[0]).orElseThrow();
        assertEquals(B, redirected.owner());
        assertEquals(new Vec3(0, 1, 0), redirected.direction());
        assertEquals(1, redirected.ageTicks());
        engine.tick();
        assertEquals(0, engine.size());
    }

    @Test
    void shutdownDuringOwnerLookupStopsReflectionAndOtherFlights() {
        ProjectileEngine[] ref = new ProjectileEngine[1];
        var engine = ref[0] = new ProjectileEngine(new ContactWorld() {
            public Optional<Vec3> position(UUID actor) {
                ref[0].close();
                return Optional.of(START);
            }
        }, actor -> REFLECT);
        for (int n = 0; n < 2; n++) engine.launch(OWNER, A, START, EAST, FAST, (o, a) -> fail());
        engine.tick();
        assertEquals(1, trail.size());
        assertEquals(0, engine.size());
        assertTrue(errors.isEmpty());
    }
}
