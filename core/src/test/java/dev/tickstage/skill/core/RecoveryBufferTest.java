package dev.tickstage.skill.core;

import dev.tickstage.skill.core.combo.Combo;
import dev.tickstage.skill.core.combo.ComboEngine;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static dev.tickstage.skill.core.CastResult.RECOVERING;
import static org.junit.jupiter.api.Assertions.*;

class RecoveryBufferTest {
    private static final UUID A = new UUID(0, 1), B = new UUID(0, 2);
    private final RecoveryBuffer<String> inputs = new RecoveryBuffer<>();
    private final List<String> received = new ArrayList<>();

    private void tick() { inputs.tick((actor, input) -> received.add(input)); }

    @Test void onlyRecoveryWithinTheConfiguredWindowCanQueue() {
        for (var result : CastResult.values()) {
            if (result != RECOVERING) assertFalse(inputs.offer(A, "cut", result, 1, 1));
        }
        assertFalse(inputs.offer(A, "cut", RECOVERING, 1, 0));
        assertFalse(inputs.offer(A, "cut", RECOVERING, 0, 3));
        assertFalse(inputs.offer(A, "cut", RECOVERING, 4, 3));
        assertThrows(IllegalArgumentException.class, () -> inputs.offer(A, "cut", RECOVERING, 1, 11));
        assertEquals(0, inputs.size());
    }

    @Test void lastEligibleInputWinsAndDispatchesOnce() {
        assertTrue(inputs.offer(A, "cut", RECOVERING, 10, 10));
        assertTrue(inputs.offer(B, "guard", RECOVERING, 1, 1));
        tick();
        assertEquals(List.of("guard"), received);
        assertTrue(inputs.offer(A, "dash", RECOVERING, 2, 3));
        assertFalse(inputs.offer(A, "stun", CastResult.CONTROLLED, 2, 3));
        tick();
        assertEquals(1, inputs.size());
        tick();
        assertEquals(List.of("guard", "dash"), received);
        for (int i = 0; i < 15; i++) tick();
        assertEquals(2, received.size());
        assertEquals(0, inputs.size());
    }

    @Test void disconnectAndReloadRemovePendingInputsEvenDuringDispatch() {
        inputs.offer(A, "a", RECOVERING, 1, 1);
        inputs.offer(B, "b", RECOVERING, 1, 1);
        inputs.tick((actor, input) -> {
            assertEquals(A, actor);
            inputs.forget(B);
            inputs.offer(B, "next", RECOVERING, 1, 1);
            inputs.tick((id, name) -> fail("recursive tick"));
        });
        tick();
        assertEquals(List.of("next"), received);
        inputs.offer(A, "a", RECOVERING, 1, 1);
        inputs.offer(B, "b", RECOVERING, 1, 1);
        inputs.tick((actor, input) -> {
            assertEquals(A, actor);
            inputs.clear();
        });
        assertEquals(0, inputs.size());
    }

    @Test void callbackErrorsNeverLeaveExpiredInputsPending() {
        inputs.offer(A, "a", RECOVERING, 1, 1);
        inputs.offer(B, "b", RECOVERING, 1, 1);
        assertThrows(IllegalStateException.class, () -> inputs.tick((id, name) -> {
            inputs.offer(A, "next", RECOVERING, 1, 1);
            throw new IllegalStateException();
        }));
        assertEquals(1, inputs.size());
        tick();
        assertEquals(List.of("next"), received);
    }

    @Test void comboWindowIncludesLastTickAndNeverFallsBackToAnIdenticalFirstSkill() {
        var combos = new ComboEngine();
        var combo = new Combo("double", List.of(new Combo.Step("cut", 3), new Combo.Step("cut", 1)));
        assertEquals(0, combos.pendingStep(A, combo, 10));
        assertTrue(combos.trigger(A, combo, skill -> true));
        assertEquals(1, combos.pendingStep(A, combo, 3));
        assertEquals(-1, combos.pendingStep(A, combo, 4));
        combos.tick();
        assertEquals(-1, combos.pendingStep(A, combo, 3));
        assertEquals(1, combos.pendingStep(A, combo, 2));
        combos.tick();
        combos.tick();
        assertEquals(1, combos.pendingStep(A, combo, 0));
        assertEquals(-1, combos.pendingStep(A, combo, 1));
        combos.tick();
        assertEquals(0, combos.pendingStep(A, combo, 0));
    }

    @Test void retireOnlySelectedPackIntents() {
        inputs.offer(A, "drop", RECOVERING, 1, 2);
        inputs.offer(B, "keep", RECOVERING, 1, 2);
        inputs.removeIf("drop"::equals);
        tick();
        assertEquals(List.of("keep"), received);
        assertEquals(0, inputs.size());
    }
}
