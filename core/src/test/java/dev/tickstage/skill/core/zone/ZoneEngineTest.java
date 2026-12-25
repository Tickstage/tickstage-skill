package dev.tickstage.skill.core.zone;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.CombatWorld;
import dev.tickstage.skill.core.DamageRequest;
import dev.tickstage.skill.core.DamageResult;
import dev.tickstage.skill.core.geometry.AreaQuery;
import dev.tickstage.skill.core.geometry.AreaAnchor;
import dev.tickstage.skill.core.geometry.AreaTarget;
import dev.tickstage.skill.core.geometry.GroundPoint;
import dev.tickstage.skill.core.geometry.AreaShape;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ZoneEngineTest {
    private static final UUID CASTER = new UUID(0, 1), A = new UUID(0, 2), B = new UUID(0, 3);
    private static final AreaShape SHAPE = new AreaShape.Sphere(4);
    private static final List<Action> ENTER = List.of(new Action.Fx("enter"));
    private static final List<Action> PULSE = List.of(new Action.Fx("pulse"));
    private static final List<Action> EXIT = List.of(new Action.Fx("exit"));
    private static final List<Action> EXPIRE = List.of(new Action.Fx("expire"));

    private final List<String> events = new ArrayList<>();
    private final Set<UUID> dead = new HashSet<>();
    private List<UUID> inside = List.of(A);
    private UUID anchor = CASTER;
    private int samples;
    private int errors;
    private Runnable duringQuery = () -> {};
    private ZoneEngine.Listener callback = (id, caster, target, center, skillId, effects) -> {};
    private final ZoneEngine engine = new ZoneEngine(new World(), this::record);

    private void record(long id, UUID caster, UUID target, UUID center, String skillId, List<Action> effects) {
        assertTrue(engine.current(id));
        assertEquals(CASTER, caster);
        assertEquals(anchor, center);
        String effect = ((Action.Fx) effects.getFirst()).id();
        events.add(engine.currentTick() + "/" + skillId + "/" + effect + "/" + target.getLeastSignificantBits());
        callback.effects(id, caster, target, center, skillId, effects);
    }

    private static ZoneSpec spec(boolean atCaster, int duration, int interval) {
        return new ZoneSpec(SHAPE, atCaster ? AreaAnchor.CASTER : AreaAnchor.TARGET, 4, true, duration, interval,
                ENTER, PULSE, EXIT, EXPIRE,
                null, AreaTarget.ENEMIES, null, null, AreaQuery.Selection.DEFAULT);
    }

    private void ticks(int count) {
        for (int i = 0; i < count; i++) engine.tick();
    }

    @Test void castCleanupIsSilentAndDoesNotRemoveZonesAnchoredOnTheOwner() {
        long old = engine.create(CASTER, A, "old", named(true, "trap"), 10);
        long peer = engine.create(B, CASTER, "peer", named(false, "trap"),
                (id, caster, target, center, skill, effects) -> {}, 10);
        long replacement = engine.create(CASTER, A, "new", named(true, "trap"), 11);
        engine.create(CASTER, A, "other", named(true, "other"), 10);
        engine.create(CASTER, A, "legacy", spec(true, 12, 3));
        assertFalse(engine.current(old));
        assertEquals(1, engine.countCast(CASTER, 10));
        events.clear();
        assertEquals(1, engine.clearCast(CASTER, 10));
        assertEquals(0, engine.clearCast(CASTER, 10));
        assertEquals(0, engine.clearCast(CASTER, 0));
        assertTrue(engine.current(replacement));
        assertTrue(engine.has(CASTER, "trap"));
        assertFalse(engine.has(CASTER, "other"));
        assertEquals(2, engine.clearOwned(CASTER));
        assertEquals(1, engine.pendingTasks());
        assertTrue(engine.current(peer));
        assertTrue(events.isEmpty());
        ticks(6);
        assertEquals(0, engine.pendingTasks());
        assertEquals(0, engine.countCast(B, 10));
    }

    @Test void reentrantClearOfNewZoneRestoresPredecessorAndStopsEnterBatch() {
        inside = List.of(A, B);
        var old = engine.create(CASTER, A, "old", named(true, "trap"), 21);
        events.clear();
        callback = (id, caster, target, center, skill, actions) -> assertEquals(1, engine.clearCast(CASTER, 22));
        assertEquals(0, engine.create(CASTER, A, "new", named(true, "trap"), 22));
        assertEquals(List.of("0/new/enter/2"), events);
        assertTrue(engine.current(old));
        assertTrue(engine.has(CASTER, "trap"));
        assertEquals(1, engine.pendingTasks());
        assertEquals(1, engine.clearCast(CASTER, 21));
        assertEquals(0, engine.pendingTasks());
    }

    @Test void allZonesAreUnpublishedBeforeVisualStopCallbacks() {
        class Host extends World {
            ZoneEngine zones;
            int stopped;
            @Override public UUID startZoneFx(Action.Fx fx, UUID caster, UUID center, GroundPoint point) {
                return UUID.randomUUID();
            }
            @Override public void stopZoneFx(UUID instance) {
                stopped++;
                assertEquals(0, zones.countCast(CASTER, 30));
                assertEquals(0, zones.clearCast(CASTER, 30));
            }
        }
        var host = new Host();
        var zones = host.zones = new ZoneEngine(host, (id, caster, target, center, skill, actions) -> {});
        zones.create(CASTER, A, "ice", visual("one", "studio:ice"), 30);
        zones.create(CASTER, A, "ice", visual("two", "studio:ice"), 30);
        assertEquals(2, zones.clearCast(CASTER, 30));
        assertEquals(2, host.stopped);
        assertEquals(0, zones.pendingTasks());
    }

    @Test void fixedPointZoneUsesTheOriginatingCast() {
        var host = new World() {
            @Override public boolean pointActive(UUID caster, GroundPoint point) { return true; }
            @Override public AreaQuery areas() {
                return search -> {
                    assertNotNull(search.point());
                    return List.of(A);
                };
            }
        };
        var point = new GroundPoint(B, new dev.tickstage.skill.core.projectile.Vec3(1, 0, 0), 0);
        var fixed = new ZoneSpec(SHAPE, AreaAnchor.POINT, 4, true, 6, 3,
                ENTER, PULSE, EXIT, EXPIRE,
                "fixed", AreaTarget.ENEMIES, null, null, AreaQuery.Selection.DEFAULT);
        var zones = new ZoneEngine(host, (id, caster, target, center, skill, actions) -> fail());
        assertTrue(zones.createAt(CASTER, point, "field", fixed, (id, caster, target, center, skill, actions) -> {
            assertTrue(zones.current(id));
            assertEquals(ENTER, actions);
            events.add(skill);
        }, 15) > 0);
        assertEquals(1, zones.countCast(CASTER, 15));
        assertEquals(1, zones.clearCast(CASTER, 15));
        assertEquals(List.of("field"), events);
    }

    @Test
    void membershipIsSampledOnlyWhenDueAndFinalPulsePrecedesExpiry() {
        long id = engine.create(CASTER, A, "fire", spec(true, 6, 3));
        assertEquals(List.of("0/fire/enter/2"), events);
        inside = List.of(B, B);
        ticks(2);
        assertEquals(1, samples);
        assertEquals(1, engine.pendingTasks());
        engine.tick();
        assertEquals(List.of("0/fire/enter/2", "3/fire/exit/2", "3/fire/enter/3", "3/fire/pulse/3"), events);
        events.clear();
        inside = List.of(A, B);
        ticks(3);
        assertEquals(List.of("6/fire/enter/2", "6/fire/pulse/2", "6/fire/pulse/3",
                "6/fire/expire/2", "6/fire/expire/3"), events);
        assertEquals(3, samples);
        assertFalse(engine.current(id));
        assertEquals(0, engine.pendingTasks());
    }

    @Test
    void expiryBetweenIntervalsResamplesWithoutInventingAPulse() {
        anchor = A;
        engine.create(CASTER, A, "ice", spec(false, 2, 8));
        inside = List.of(B);
        ticks(2);
        assertEquals(List.of("0/ice/enter/2", "2/ice/exit/2", "2/ice/enter/3", "2/ice/expire/3"), events);
        assertEquals(0, engine.size());
    }

    @Test
    void wakeOrderUsesCreationOrderEvenWhenEarlierZoneWasRescheduledLast() {
        engine.create(CASTER, A, "first", spec(true, 6, 2));
        engine.create(CASTER, A, "second", spec(true, 6, 3));
        ticks(5);
        events.clear();
        engine.tick();
        assertEquals(List.of("6/first/pulse/2", "6/first/expire/2", "6/second/pulse/2",
                "6/second/expire/2"), events);
    }

    @Test
    void forgottenPrimaryOnlyEndsTheZoneWhenItIsTheAnchor() {
        long id = engine.create(CASTER, A, "caster", spec(true, 5, 1));
        engine.forget(A);
        dead.add(A);
        inside = List.of(B);
        engine.tick();
        assertTrue(engine.current(id));
        assertEquals(List.of("0/caster/enter/2", "1/caster/enter/3", "1/caster/pulse/3"), events);
        engine.forget(CASTER);
        assertEquals(0, engine.pendingTasks());
        anchor = B;
        engine.create(CASTER, B, "target", spec(false, 5, 2));
        engine.forget(B);
        assertEquals(0, engine.size());
        assertEquals(0, engine.pendingTasks());
    }

    @Test
    void cancelDuringLastPulseSuppressesExpiryAndPeerCallbacks() {
        long first = engine.create(CASTER, A, "first", spec(true, 1, 1));
        long second = engine.create(CASTER, A, "second", spec(true, 1, 1));
        callback = (id, caster, target, center, skill, actions) -> {
            assertEquals(first, id);
            assertTrue(engine.cancel(second));
            assertTrue(engine.cancel(id));
            assertFalse(engine.cancel(id));
            assertEquals(0, engine.create(caster, target, skill, spec(true, 1, 1)));
            engine.tick();
        };
        events.clear();
        engine.tick();
        assertEquals(List.of("1/first/pulse/2"), events);
        assertEquals(1, engine.currentTick());
        assertEquals(0, engine.pendingTasks());
    }

    @Test
    void forgetDuringEnterSuppressesRemainingStaleTargets() {
        inside = List.of(A, B);
        callback = (id, caster, target, center, skill, actions) -> engine.forget(B);
        engine.create(CASTER, A, "zone", spec(true, 1, 1));
        assertEquals(List.of("0/zone/enter/2"), events);
        dead.add(B);
        engine.tick();
        assertEquals(List.of("0/zone/enter/2", "1/zone/pulse/2", "1/zone/expire/2"), events);
    }

    @Test
    void closeDuringQueryPreventsAllEffectsAndScheduling() {
        duringQuery = engine::close;
        assertEquals(0, engine.create(CASTER, A, "zone", spec(true, 2, 2)));
        assertEquals(0, engine.create(CASTER, A, "later", spec(true, 2, 2)));
        assertTrue(events.isEmpty());
        assertEquals(0, engine.size());
        assertEquals(0, engine.pendingTasks());
    }

    @Test
    void failedListenerAndDiagnosticsDoNotBreakOtherZones() {
        engine.create(CASTER, A, "bad", spec(true, 2, 1));
        engine.create(CASTER, A, "good", spec(true, 2, 1));
        callback = (id, caster, target, center, skill, actions) -> {
            if (skill.equals("bad")) throw new IllegalStateException();
        };
        ticks(2);
        assertEquals(1, errors);
        assertEquals("2/good/expire/2", events.getLast());
        assertEquals(0, engine.size());
    }

    @Test
    void lastEnterKillingTheAnchorLeavesNoPendingTask() {
        anchor = A;
        callback = (id, caster, target, center, skill, actions) -> dead.add(target);
        assertEquals(0, engine.create(CASTER, A, "zone", spec(false, 50, 10)));
        assertEquals(0, engine.pendingTasks());
        assertEquals(0, engine.size());
    }

    @Test
    void deadAnchorsCancelSilentlyAndDeadMembersReceiveNoExit() {
        engine.create(CASTER, A, "zone", spec(true, 2, 1));
        dead.add(A);
        inside = List.of();
        engine.tick();
        dead.add(CASTER);
        engine.tick();
        assertEquals(List.of("0/zone/enter/2"), events);
        assertEquals(0, engine.size());
        assertEquals(2, samples);
    }

    @Test
    void specRejectsInvalidSchedulingShapesAndDelayedEffects() {
        assertThrows(IllegalArgumentException.class, () -> spec(true, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> spec(true, 1, 0));
        assertThrows(IllegalArgumentException.class, () -> new ZoneSpec(new AreaShape.Cone(1, 1), AreaAnchor.CASTER, 1, true, 1, 1,
                ENTER, PULSE, EXIT, EXPIRE,
                null, AreaTarget.ENEMIES, null, null, AreaQuery.Selection.DEFAULT));
        assertThrows(IllegalArgumentException.class, () -> new ZoneSpec(SHAPE, AreaAnchor.CASTER, 65, true, 1, 1,
                ENTER, PULSE, EXIT, EXPIRE,
                null, AreaTarget.ENEMIES, null, null, AreaQuery.Selection.DEFAULT));
        assertThrows(IllegalArgumentException.class, () -> new ZoneSpec(SHAPE, AreaAnchor.CASTER, 1, true, 1, 1,
                List.of(new Action.Delay(1)), PULSE, EXIT, EXPIRE,
                null, AreaTarget.ENEMIES, null, null, AreaQuery.Selection.DEFAULT));
        assertThrows(IllegalArgumentException.class, () -> new ZoneSpec(SHAPE, AreaAnchor.CASTER, 1, true, 1, 1,
                List.of(), List.of(), List.of(), List.of(),
                null, AreaTarget.ENEMIES, null, null, AreaQuery.Selection.DEFAULT));
    }

    private static ZoneSpec named(boolean atCaster, String key) {
        return new ZoneSpec(SHAPE, atCaster ? AreaAnchor.CASTER : AreaAnchor.TARGET, 4, true, 6, 3,
                ENTER, PULSE, EXIT, EXPIRE,
                key, AreaTarget.ENEMIES, null, null, AreaQuery.Selection.DEFAULT);
    }

    @Test void optionalKeyUsesSkillIdRulesAndUnnamedZonesRemainIndependent() {
        assertNull(spec(true, 6, 3).key());
        assertEquals("pack:trap", named(true, "pack:trap").key());
        for (String invalid : List.of("", "A", "a:b:c", "a".repeat(97)))
            assertThrows(IllegalArgumentException.class, () -> named(true, invalid));
        var unnamed = engine.create(CASTER, A, "plain", spec(true, 6, 3));
        engine.create(CASTER, A, "other", spec(true, 6, 3));
        engine.create(CASTER, A, "named", named(true, "trap"));
        assertFalse(engine.has(CASTER, null));
        assertFalse(engine.end(CASTER, null, true));
        assertTrue(engine.end(CASTER, "trap", false));
        assertTrue(engine.current(unnamed));
        assertEquals(2, engine.pendingTasks());
    }

    @Test void replacementIsSilentAndIsolatedByCasterAndKey() {
        var old = engine.create(CASTER, A, "old", named(true, "trap"));
        var separate = engine.create(CASTER, A, "keep", named(true, "other"));
        var peer = engine.create(B, CASTER, "peer", named(false, "trap"),
                (id, caster, target, center, skillId, actions) -> {});
        events.clear();
        var replacement = engine.create(CASTER, B, "new", named(true, "trap"));
        assertEquals(List.of("0/new/enter/2"), events);
        assertEquals(3, engine.size());
        assertEquals(3, engine.pendingTasks());
        assertFalse(engine.current(old));
        assertFalse(engine.cancel(old));
        assertTrue(engine.current(replacement));
        assertTrue(engine.has(CASTER, "trap"));
        assertTrue(engine.has(B, "trap"));
        assertTrue(engine.end(CASTER, "trap", false));
        assertFalse(engine.end(CASTER, "trap", false));
        assertEquals(List.of("0/new/enter/2"), events);
        assertFalse(engine.has(CASTER, "trap"));
        assertTrue(engine.current(peer));
        assertTrue(engine.current(separate));
        assertTrue(engine.cancel(peer));
        assertFalse(engine.has(B, "trap"));
        ticks(6);
        assertFalse(engine.has(CASTER, "other"));
        assertEquals(0, engine.pendingTasks());
        assertEquals(0, engine.size());
    }

    @Test void failedReplacementKeepsOnlyTheStillLivePredecessor() {
        var old = engine.create(CASTER, A, "original", named(true, "trap"));
        callback = (id, caster, target, center, skill, actions) -> {
            if (skill.equals("bad")) throw new IllegalStateException("enter failed");
        };
        assertEquals(0, engine.create(CASTER, B, "bad", named(true, "trap")));
        assertEquals(1, errors);
        assertTrue(engine.has(CASTER, "trap"));
        assertTrue(engine.current(old));
        assertEquals(1, engine.pendingTasks());
        callback = (id, caster, target, center, skill, actions) -> engine.forget(caster);
        assertEquals(0, engine.create(CASTER, A, "cancelled", named(true, "trap")));
        assertFalse(engine.has(CASTER, "trap"));
        assertFalse(engine.current(old));
        assertEquals(0, engine.pendingTasks());
    }

    @Test void earlyExpiryOnlyAffectsFreshOccupantsWithTheOriginalCallback() {
        anchor = A;
        var captured = new ArrayList<UUID>();
        var original = engine.create(CASTER, A, "original", named(false, "trap"),
                (id, caster, target, center, skillId, actions) -> {
                    assertTrue(engine.current(id));
                    assertEquals(CASTER, caster);
                    assertEquals(A, center);
                    assertEquals("original", skillId);
                    if (actions.equals(EXPIRE)) captured.add(target);
                    else assertEquals(ENTER, actions);
                });
        ticks(2);
        inside = List.of(B, CASTER, B);
        assertTrue(engine.end(CASTER, "trap", true));
        assertEquals(2, samples);
        assertEquals(List.of(B), captured);
        assertTrue(events.isEmpty());
        assertFalse(engine.current(original));
        assertFalse(engine.has(CASTER, "trap"));
        assertFalse(engine.end(CASTER, "trap", true));
        ticks(10);
        assertEquals(2, samples);
        assertEquals(0, engine.pendingTasks());
        assertEquals(0, engine.size());
    }

    @Test void detonationRejectsRecursiveExpiryButAllowsSilentCancellation() {
        engine.create(CASTER, A, "one", named(true, "one"));
        engine.create(CASTER, A, "two", named(true, "two"));
        inside = List.of(A, B);
        events.clear();
        callback = (id, caster, target, center, skill, actions) -> {
            assertEquals(EXPIRE, actions);
            assertFalse(engine.end(caster, "one", true));
            assertFalse(engine.end(caster, "two", true));
            assertTrue(engine.end(caster, "one", false));
            assertFalse(engine.current(id));
            assertTrue(engine.end(caster, "two", false));
            assertEquals(0, engine.create(caster, target, "more", named(true, "one")));
            engine.tick();
        };
        assertTrue(engine.end(CASTER, "one", true));
        assertEquals(List.of("0/one/expire/2"), events);
        assertEquals(0, engine.pendingTasks());
        assertEquals(0, engine.size());
        assertEquals(0, engine.currentTick());
    }

    @Test void earlyExpiryCleanupSurvivesErrorsAndReentrantInvalidation() {
        var spec = named(true, "trap");
        engine.create(CASTER, A, "broken", spec);
        callback = (id, caster, target, center, skill, actions) -> { throw new IllegalStateException(); };
        assertTrue(engine.end(CASTER, "trap", true));
        assertEquals(1, errors);
        assertFalse(engine.has(CASTER, "trap"));
        assertEquals(0, engine.pendingTasks());
        callback = (id, caster, target, center, skill, actions) -> {};
        engine.create(CASTER, A, "cancelled", spec);
        events.clear();
        duringQuery = () -> assertTrue(engine.end(CASTER, "trap", false));
        assertTrue(engine.end(CASTER, "trap", true));
        assertTrue(events.isEmpty());
        assertFalse(engine.has(CASTER, "trap"));
        duringQuery = () -> {};
        engine.create(CASTER, A, "closed", spec);
        duringQuery = engine::close;
        assertTrue(engine.end(CASTER, "trap", true));
        assertFalse(engine.has(CASTER, "trap"));
        assertEquals(0, engine.pendingTasks());
        assertEquals(0, engine.size());
    }

    @Test void lostAnchorAndForgottenMembersNeverReceiveExpiry() {
        anchor = A;
        engine.create(CASTER, A, "trap", named(false, "trap"));
        engine.forget(A);
        assertFalse(engine.has(CASTER, "trap"));
        engine.create(CASTER, A, "trap", named(false, "trap"));
        events.clear();
        dead.add(A);
        assertTrue(engine.end(CASTER, "trap", true));
        assertTrue(events.isEmpty());
        assertFalse(engine.has(CASTER, "trap"));
        dead.clear();
        engine.create(CASTER, A, "trap", named(false, "trap"));
        inside = List.of(A, B);
        events.clear();
        duringQuery = () -> engine.forget(B);
        assertTrue(engine.end(CASTER, "trap", true));
        assertEquals(List.of("0/trap/expire/2"), events);
    }

    @Test void actorMayBeBothAnchorAndMemberAndRetainsItsIndexAfterLeaving() {
        anchor = A;
        inside = List.of(A, B);
        var anchored = engine.create(CASTER, A, "ice", named(false, "trap"));
        inside = List.of(B);
        ticks(3);
        assertTrue(events.contains("3/ice/exit/2"));
        assertTrue(engine.current(anchored));
        engine.forget(A);
        assertFalse(engine.current(anchored));
        assertFalse(engine.has(CASTER, "trap"));
        assertEquals(0, engine.pendingTasks());
        engine.forget(B);
        engine.forget(CASTER);
    }

    @Test void leavingAndReenteringAcrossOverlappingZonesMaintainsMembership() {
        inside = List.of(A, B);
        var first = engine.create(CASTER, A, "ice", spec(true, 6, 1));
        var second = engine.create(CASTER, B, "wind", spec(true, 6, 1));
        engine.forget(A);
        events.clear();
        ticks(1);
        assertEquals(2, events.stream().filter(e -> e.contains("/enter/2")).count());
        assertTrue(engine.cancel(first));
        engine.forget(B);
        events.clear();
        ticks(1);
        assertTrue(events.contains("2/wind/enter/3"));
        engine.forget(CASTER);
        assertFalse(engine.current(second));
        assertEquals(0, engine.size());
        assertEquals(0, engine.pendingTasks());
    }

    private static ZoneSpec visual(String name, String id) {
        return new ZoneSpec(SHAPE, AreaAnchor.CASTER, 4, true, 6, 2,
                ENTER, PULSE, EXIT, EXPIRE,
                name, AreaTarget.ENEMIES, new Action.Fx(id, Action.Fx.Anchor.CASTER), null, AreaQuery.Selection.DEFAULT);
    }

    @Test void boundaryHandlesCloseOnReplacementForgetExpirationAndShutdown() {
        var stopped = new ArrayList<Integer>();
        var host = new World() {
            int started;
            @Override public AreaVisual boundary(UUID caster, UUID center, GroundPoint point, ZoneSpec spec) {
                int id = ++started;
                return new AreaVisual() {
                    public void refresh() { assertFalse(stopped.contains(id)); }
                    public void close() { stopped.add(id); }
                };
            }
        };
        try (var zones = new ZoneEngine(host, (id, caster, target, center, skill, effects) -> {})) {
            var spec = visual("ice", Action.Fx.BOUNDARY);
            zones.create(CASTER, A, "ice", spec);
            zones.create(CASTER, A, "ice", spec);
            assertEquals(List.of(1), stopped);
            zones.forget(CASTER);
            assertEquals(List.of(1, 2), stopped);
            zones.create(CASTER, A, "ice", spec);
            for (int i = 0; i < 6; i++) zones.tick();
            assertEquals(List.of(1, 2, 3), stopped);
            zones.create(CASTER, A, "ice", spec);
        }
        assertEquals(List.of(1, 2, 3, 4), stopped);
    }

    @Test void boundariesAreIndependentOfVictimCountAndNeverRedrawnOnExpiry() {
        var times = new ArrayList<Long>();
        var host = new World() {
            @Override public void zoneBoundary(UUID caster, UUID center, GroundPoint point, AreaShape shape) {
                assertEquals(CASTER, center);
                assertNull(point);
                assertSame(SHAPE, shape);
                times.add((long) samples);
            }
        };
        var zones = new ZoneEngine(host, (id, caster, target, center, skill, effects) -> {});
        inside = List.of();
        zones.create(CASTER, A, "ice", visual("ice", Action.Fx.BOUNDARY));
        inside = List.of(A, B);
        for (int i = 0; i < 6; i++) zones.tick();
        assertEquals(List.of(1L, 2L, 3L), times);
        assertEquals(4, samples);
        assertEquals(0, zones.size());
    }

    @Test void successfulReplacementReleasesBudgetBeforeStartingAndEveryTerminalPathStopsExactlyOnce() {
        class VisualWorld extends World {
            final List<UUID> live = new ArrayList<>();
            int starts, stops;
            @Override public UUID startZoneFx(Action.Fx fx, UUID caster, UUID center, GroundPoint point) {
                assertTrue(live.isEmpty());
                var handle = new UUID(1, ++starts);
                live.add(handle);
                return handle;
            }
            @Override public void stopZoneFx(UUID instance) {
                assertTrue(live.remove(instance));
                stops++;
            }
        }
        var host = new VisualWorld();
        var zones = new ZoneEngine(host, (id, caster, target, center, skill, effects) -> {});
        var field = visual("ice", "studio:field");
        zones.create(CASTER, A, "ice", field);
        zones.create(CASTER, A, "ice", field);
        assertEquals(1, host.stops);
        assertTrue(zones.end(CASTER, "ice", true));
        zones.create(CASTER, A, "ice", field);
        for (int i = 0; i < 6; i++) zones.tick();
        zones.create(CASTER, A, "ice", field);
        zones.forget(CASTER);
        zones.create(CASTER, A, "ice", field);
        zones.close();
        zones.close();
        assertEquals(5, host.starts);
        assertEquals(5, host.stops);
        assertTrue(host.live.isEmpty());
    }

    @Test void synchronousDetachDuringStartReleasesTheLateHandleEvenWhenStopThrows() {
        class VisualWorld extends World {
            ZoneEngine zones;
            int stops;
            @Override public UUID startZoneFx(Action.Fx fx, UUID caster, UUID center, GroundPoint point) {
                zones.forget(caster);
                return B;
            }
            @Override public void stopZoneFx(UUID instance) {
                assertEquals(B, instance);
                stops++;
                throw new IllegalStateException("already stopped");
            }
        }
        var host = new VisualWorld();
        host.zones = new ZoneEngine(host, (id, caster, target, center, skill, effects) -> {});
        assertEquals(0, host.zones.create(CASTER, A, "ice", visual("ice", "studio:field")));
        assertEquals(0, host.zones.size());
        assertEquals(0, host.zones.pendingTasks());
        assertEquals(1, host.stops);
        assertEquals(1, errors);
    }

    @Test void brokenVisualNeverRetriesOrCancelsZoneEffects() {
        var host = new World() {
            @Override public UUID startZoneFx(Action.Fx fx, UUID caster, UUID center, GroundPoint point) {
                throw new IllegalStateException("renderer failed");
            }
        };
        var zones = new ZoneEngine(host, (id, caster, target, center, skill, effects) -> events.add(skill));
        zones.create(CASTER, A, "ice", visual("ice", "studio:field"));
        for (int i = 0; i < 6; i++) zones.tick();
        assertEquals(5, events.size());
        assertEquals(1, errors);
        assertEquals(0, zones.size());
    }

    private class World implements CombatWorld {
        public boolean active(UUID actor) { return !dead.contains(actor); }
        public AreaQuery areas() {
            return search -> {
                assertEquals(anchor, search.center());
                assertEquals(search.center(), search.primary());
                assertEquals(SHAPE, search.shape());
                assertEquals(4, search.limit());
                assertTrue(search.sight());
                samples++;
                duringQuery.run();
                return inside;
            };
        }
        public void onError(UUID caster, String skillId, RuntimeException error) {
            errors++;
            throw new IllegalStateException();
        }
        public boolean canTarget(UUID caster, UUID from, UUID target, double range) { throw new AssertionError(); }
        public Optional<UUID> nearestEnemy(UUID caster, UUID from, double radius, Set<UUID> excluded) {
            throw new AssertionError();
        }
        public double attribute(UUID actor, String key) { throw new AssertionError(); }
        public DamageResult damage(DamageRequest request) { throw new AssertionError(); }
        public void fx(String id, UUID from, UUID target) { throw new AssertionError(); }
    }
}
