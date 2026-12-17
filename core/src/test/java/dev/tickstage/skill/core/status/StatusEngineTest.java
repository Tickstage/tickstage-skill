package dev.tickstage.skill.core.status;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.Formula;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static dev.tickstage.skill.core.status.StatusDefinition.Refresh.*;
import static org.junit.jupiter.api.Assertions.*;

class StatusEngineTest implements StatusEngine.Listener {
    private static final UUID A = new UUID(0, 1), B = new UUID(0, 2), C = new UUID(0, 3);
    private static final Action.Damage PULSE = new Action.Damage(Formula.compile("caster.power"), "fire");
    private static final Action.Damage BURST = new Action.Damage(Formula.compile("5"), "fire");
    private static final StatusDefinition FIRE = fire(RESET);

    private static StatusDefinition fire(StatusDefinition.Refresh refresh) {
        return new StatusDefinition("fire", 4, 3, refresh, List.of(), 2, PULSE, BURST);
    }

    private final StatusEngine engine = new StatusEngine(this);
    private final List<String> events = new ArrayList<>();
    private Consumer<StatusInstance> onChange = s -> {};
    private Consumer<StatusInstance> onEnd = s -> {};
    private Consumer<StatusInstance> onDamage = s -> {};
    private Consumer<StatusInstance> onFull = s -> {};
    private StatusInstance last;
    private int errors;

    @Override public void changed(StatusInstance status) {
        assertTrue(engine.current(status));
        events.add("+" + status.stacks());
        last = status;
        onChange.accept(status);
    }

    @Override public void ended(StatusInstance status) {
        assertFalse(engine.current(status));
        events.add("-");
        onEnd.accept(status);
    }

    @Override public void damage(StatusInstance status, Action.Damage damage, boolean periodic) {
        assertTrue(engine.current(status));
        assertSame(periodic ? PULSE : BURST, damage);
        events.add((periodic ? "pulse" : "burst") + status.stacks());
        onDamage.accept(status);
    }

    @Override public void full(StatusInstance status) {
        events.add("full");
        onFull.accept(status);
    }

    @Override public void onError(StatusInstance status, RuntimeException error) {
        errors++;
        throw new IllegalStateException();
    }

    private void ticks(int count) {
        for (int i = 0; i < count; i++) engine.tick();
    }

    private void idle() {
        assertEquals(0, engine.size());
        assertEquals(0, engine.pendingTasks());
    }

    @Test void refreshMaintainsCadenceAndTriggersOncePerLifetime() {
        assertTrue(engine.apply(A, B, FIRE, 1));
        var first = last;
        ticks(1);
        assertTrue(engine.apply(A, B, FIRE, 5));
        assertFalse(engine.current(first));
        assertTrue(engine.apply(A, B, FIRE, 1));
        assertEquals(1, engine.pendingTasks());
        assertEquals(5, last.expiresAt());
        ticks(5);
        idle();
        assertEquals(List.of("+1", "+3", "full", "burst3", "+3", "pulse3", "pulse3", "-"), events);
        events.clear();
        assertTrue(engine.apply(A, B, FIRE, 3));
        assertEquals(List.of("+3", "full", "burst3"), events);
    }

    @Test void keepAndExtendHandleFinalPulseBeforeExpiry() {
        for (var refresh : List.of(KEEP, EXTEND)) {
            events.clear();
            long start = engine.currentTick();
            engine.apply(A, B, fire(refresh), 1);
            ticks(1);
            engine.apply(A, B, fire(refresh), 1);
            int duration = refresh == KEEP ? 4 : 8;
            assertEquals(start + duration, last.expiresAt());
            ticks(duration - 1);
            assertEquals(duration / 2, events.stream().filter("pulse2"::equals).count());
            assertEquals("-", events.getLast());
            idle();
        }
    }

    @Test void forgetCleansBothDirectionsAndSelfWithoutDisturbingOtherSources() {
        engine.apply(A, B, FIRE, 1);
        engine.apply(C, B, FIRE, 2);
        engine.apply(B, A, FIRE, 1);
        engine.apply(A, A, FIRE, 1);
        engine.forget(A);
        assertEquals(0, engine.stacks(A, B, "fire"));
        assertEquals(2, engine.stacks(C, B, "fire"));
        assertEquals(1, engine.pendingTasks());
        assertEquals(1, engine.size());
        assertTrue(engine.remove(C, B, "fire"));
        assertFalse(engine.remove(C, B, "fire"));
        idle();
    }

    @Test void reloadReplacesDefinitionAndCanBeCancelledDuringCleanup() {
        var replacement = new StatusDefinition("fire", 10, 1, RESET, List.of(), 0, null, null);
        engine.apply(A, B, FIRE, 2);
        ticks(1);
        engine.apply(A, B, replacement, 1);
        assertEquals(List.of("+2", "-", "+1", "full"), events);
        ticks(5);
        assertEquals(1, engine.pendingTasks());
        onEnd = s -> engine.forget(B);
        assertFalse(engine.apply(A, B, FIRE, 1));
        idle();
    }

    @Test void synchronousRemovalSuppressesStaleCallbacksAndRejectsRecursion() {
        onChange = s -> {
            engine.tick();
            assertFalse(engine.apply(B, C, FIRE, 1));
            engine.remove(A, B, "fire");
        };
        assertFalse(engine.apply(A, B, FIRE, 3));
        assertEquals(0, engine.currentTick());
        assertEquals(List.of("+3", "-"), events);
        onChange = s -> {};
        onFull = s -> engine.forget(A);
        assertFalse(engine.apply(A, B, FIRE, 3));
        assertEquals(List.of("+3", "-", "+3", "full", "-"), events);
        idle();
    }

    @Test void closeDuringPulseCancelsCurrentAndOtherDueInstances() {
        engine.apply(A, B, FIRE, 1);
        engine.apply(A, C, FIRE, 1);
        onDamage = s -> engine.close();
        ticks(10);
        assertEquals(List.of("+1", "+1", "pulse1", "-", "-"), events);
        assertFalse(engine.apply(A, B, FIRE, 1));
        idle();
    }

    @Test void failuresEndOnceWithoutStoppingOtherPulsesOrRetryingDamage() {
        engine.apply(A, B, FIRE, 1);
        engine.apply(C, B, FIRE, 2);
        onDamage = s -> { if (s.source().equals(A)) throw new IllegalStateException(); };
        onEnd = s -> { throw new IllegalStateException(); };
        ticks(6);
        assertEquals(List.of("+1", "+2", "pulse1", "-", "pulse2", "pulse2", "-"), events);
        assertEquals(3, errors);
        idle();
    }

    @Test void failedAttachmentGetsCleanupAndCannotTriggerBurst() {
        onChange = s -> { throw new IllegalStateException(); };
        assertFalse(engine.apply(A, B, FIRE, 3));
        assertEquals(List.of("+3", "-"), events);
        assertEquals(1, errors);
        idle();
    }

    @Test void invalidInputsDoNotScheduleAnything() {
        assertThrows(IllegalArgumentException.class, () -> engine.apply(A, B, FIRE, 0));
        assertThrows(IllegalArgumentException.class, () ->
                new StatusDefinition("fire", 10, 3, RESET, List.of(), 0, PULSE, null));
        assertThrows(IllegalArgumentException.class, () ->
                new StatusDefinition("fire", 10, 3, RESET, List.of(), 1, null, null));
        idle();
    }
}
