package dev.tickstage.skill.core.zone;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.CombatWorld;
import dev.tickstage.skill.core.DamageRequest;
import dev.tickstage.skill.core.DamageResult;
import dev.tickstage.skill.core.geometry.AreaQuery;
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
        return new ZoneSpec(SHAPE, atCaster, 4, true, duration, interval, ENTER, PULSE, EXIT, EXPIRE);
    }

    private void ticks(int count) {
        for (int i = 0; i < count; i++) engine.tick();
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
        assertThrows(IllegalArgumentException.class, () -> new ZoneSpec(new AreaShape.Cone(1, 1),
                true, 1, true, 1, 1, ENTER, PULSE, EXIT, EXPIRE));
        assertThrows(IllegalArgumentException.class, () -> new ZoneSpec(SHAPE, true, 65,
                true, 1, 1, ENTER, PULSE, EXIT, EXPIRE));
        assertThrows(IllegalArgumentException.class, () -> new ZoneSpec(SHAPE, true, 1,
                true, 1, 1, List.of(new Action.Delay(1)), PULSE, EXIT, EXPIRE));
        assertThrows(IllegalArgumentException.class, () -> new ZoneSpec(SHAPE, true, 1,
                true, 1, 1, List.of(), List.of(), List.of(), List.of()));
    }

    private class World implements CombatWorld {
        public boolean active(UUID actor) { return !dead.contains(actor); }
        public AreaQuery areas() {
            return (caster, center, aim, shape, limit, sight) -> {
                assertEquals(anchor, center);
                assertEquals(center, aim);
                assertEquals(SHAPE, shape);
                assertEquals(4, limit);
                assertTrue(sight);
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
