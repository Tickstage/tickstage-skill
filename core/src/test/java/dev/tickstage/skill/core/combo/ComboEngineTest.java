package dev.tickstage.skill.core.combo;

import dev.tickstage.skill.core.combo.Combo.Step;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ComboEngineTest {
    private static final UUID A = new UUID(0, 1), B = new UUID(0, 2);
    private static final Combo CUT = new Combo("cut", List.of(
            new Step("first", 1), new Step("second", 3), new Step("last", 1)));
    private static final Combo ARC = new Combo("arc", List.of(new Step("light", 1), new Step("heavy", 2)));
    private final ComboEngine engine = new ComboEngine();

    private void ticks(int count) {
        for (int i = 0; i < count; i++) engine.tick();
    }

    @Test void validatesIdsAndBoundsAndCopiesSteps() {
        var first = new Step("first", 1200);
        var steps = new ArrayList<>(Collections.nCopies(16, first));
        var combo = new Combo("pack:cut", steps);
        steps.clear();
        assertEquals(16, combo.steps().size());
        assertThrows(UnsupportedOperationException.class, () -> combo.steps().clear());
        assertThrows(IllegalArgumentException.class, () -> new Combo("Bad", combo.steps()));
        assertThrows(IllegalArgumentException.class, () -> new Combo("cut", List.of(first)));
        assertThrows(IllegalArgumentException.class, () -> new Combo("cut", Collections.nCopies(17, first)));
        assertThrows(IllegalArgumentException.class, () -> new Step("Bad", 1));
        assertThrows(IllegalArgumentException.class, () -> new Step("first", 0));
        assertThrows(IllegalArgumentException.class, () -> new Step("first", 1201));
    }

    @Test void everyWindowIncludesItsLastTickAndFinishWrapsToFirst() {
        var casts = new ArrayList<String>();
        assertEquals("first", engine.next(A, CUT));
        assertEquals(0, engine.size());
        assertTrue(engine.trigger(A, CUT, casts::add));
        assertEquals("second", engine.next(A, CUT));
        engine.tick();
        assertTrue(engine.trigger(A, CUT, casts::add));
        assertEquals(1, engine.size());
        ticks(3);
        assertEquals("last", engine.next(A, CUT));
        assertTrue(engine.trigger(A, CUT, casts::add));
        assertEquals("first", engine.next(A, CUT));
        assertEquals(0, engine.size());
        assertFalse(engine.trigger(A, CUT, casts::add));
        assertEquals(List.of("first", "second", "last"), casts);
        engine.tick();
        assertTrue(engine.trigger(A, CUT, casts::add));
    }

    @Test void failuresCanRetryWithoutExtendingOrAdvancing() {
        assertFalse(engine.trigger(A, CUT, skill -> false));
        assertEquals(0, engine.size());
        assertTrue(engine.trigger(A, CUT, "first"::equals));
        engine.tick();
        assertFalse(engine.trigger(A, CUT, skill -> false));
        assertEquals("second", engine.next(A, CUT));
        engine.tick();
        assertEquals("first", engine.next(A, CUT));
        assertEquals(0, engine.size());
    }

    @Test void independentPlayersAndCombosExpireWithoutAnotherInput() {
        assertTrue(engine.trigger(A, CUT, skill -> true));
        assertTrue(engine.trigger(B, CUT, skill -> true));
        assertTrue(engine.trigger(A, ARC, skill -> true));
        assertEquals(3, engine.size());
        engine.tick();
        assertTrue(engine.trigger(A, CUT, "second"::equals));
        engine.tick();
        assertEquals("last", engine.next(A, CUT));
        assertEquals("first", engine.next(B, CUT));
        assertEquals("light", engine.next(A, ARC));
        assertEquals(1, engine.size());
        ticks(3);
        assertEquals(0, engine.size());
    }

    @Test void nestedTriggerAndTickAreRejectedAndExceptionsLeaveNoGuard() {
        assertTrue(engine.trigger(A, CUT, skill -> {
            assertFalse(engine.trigger(A, CUT, ignored -> fail("recursive cast")));
            engine.tick();
            return true;
        }));
        assertFalse(engine.trigger(A, CUT, ignored -> fail("duplicate cast")));
        engine.tick();
        assertThrows(IllegalStateException.class, () -> engine.trigger(A, CUT, skill -> {
            throw new IllegalStateException("cast failed");
        }));
        assertTrue(engine.trigger(A, CUT, "second"::equals));
    }

    @Test void forgetClearsOnlyOneActorIncludingSameTickDebounce() {
        engine.trigger(A, ARC, skill -> true);
        engine.trigger(B, ARC, skill -> true);
        engine.forget(A);
        assertEquals(1, engine.size());
        assertTrue(engine.trigger(A, ARC, "light"::equals));
        assertFalse(engine.trigger(B, ARC, skill -> true));
        engine.clear();
        assertEquals(0, engine.size());
        assertTrue(engine.trigger(B, ARC, "light"::equals));
        ticks(2);
        assertEquals(0, engine.size());
    }

    @Test void callbackCleanupCannotResurrectInFlightProgress() {
        engine.trigger(B, ARC, skill -> true);
        assertTrue(engine.trigger(A, CUT, skill -> {
            engine.forget(A);
            return true;
        }));
        assertEquals("first", engine.next(A, CUT));
        assertEquals(1, engine.size());
        assertTrue(engine.trigger(A, CUT, skill -> {
            engine.forget(B);
            return true;
        }));
        assertEquals("second", engine.next(A, CUT));
        engine.tick();
        assertTrue(engine.trigger(A, CUT, skill -> {
            engine.clear();
            return true;
        }));
        ticks(10);
        assertEquals(0, engine.size());
        assertEquals("first", engine.next(A, CUT));
    }

    @Test void changedDefinitionReplacesStaleCursorAndCancelsItsOldExpiry() {
        engine.trigger(A, CUT, skill -> true);
        engine.tick();
        engine.trigger(A, CUT, skill -> true);
        engine.tick();
        var changed = new Combo("cut", List.of(new Step("new", 5), new Step("finish", 5)));
        assertEquals("new", engine.next(A, changed));
        assertTrue(engine.trigger(A, changed, "new"::equals));
        ticks(5);
        assertEquals("finish", engine.next(A, changed));
        engine.tick();
        assertEquals(0, engine.size());
    }

    @Test void retirementPreservesOtherComboAndExpiry() {
        assertTrue(engine.trigger(A, CUT, id -> true));
        assertTrue(engine.trigger(A, ARC, id -> true));
        engine.clearCombos(java.util.Set.of("cut"));
        assertEquals("first", engine.next(A, CUT));
        assertEquals("heavy", engine.next(A, ARC));
        ticks(3);
        assertEquals(0, engine.size());
    }
}
