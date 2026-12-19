package dev.tickstage.skill.core.passive;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static dev.tickstage.skill.core.passive.PassiveTrigger.*;
import static org.junit.jupiter.api.Assertions.*;

class PassiveQueueTest {
    private static final UUID A = new UUID(0, 1), B = new UUID(0, 2), C = new UUID(0, 3);
    private static final Passive SPARK = new Passive("spark", MELEE_HIT, "storm:bolt");
    private static final Passive WARD = new Passive("ward", DAMAGED, "shield");
    private final PassiveQueue queue = new PassiveQueue(4);
    private record Event(UUID actor, UUID other, Passive passive) {}
    private final List<Event> events = new ArrayList<>();

    private void record(UUID actor, UUID other, Passive passive) {
        events.add(new Event(actor, other, passive));
    }

    @Test void validatesDefinitionAndCapacity() {
        assertThrows(IllegalArgumentException.class, () -> new Passive("", MELEE_HIT, "ok"));
        assertThrows(IllegalArgumentException.class, () -> new Passive("ok", DAMAGED, "Bad"));
        assertThrows(NullPointerException.class, () -> new Passive("ok", null, "ok"));
        assertThrows(IllegalArgumentException.class, () -> new PassiveQueue(-1));
        var disabled = new PassiveQueue(0);
        assertFalse(disabled.offer(A, B, SPARK));
        assertEquals(1, disabled.dropped());
        assertEquals(0, disabled.size());
    }

    @Test void preservesOrderAndFirstCounterpartForEachActorAndId() {
        assertTrue(queue.offer(A, B, SPARK));
        assertTrue(queue.offer(B, A, SPARK));
        assertFalse(queue.offer(A, C, new Passive("spark", DAMAGED, "changed")));
        assertTrue(queue.offer(A, null, WARD));
        assertEquals(3, queue.size());
        assertEquals(1, queue.dropped());
        queue.drain(this::record);
        assertEquals(List.of(new Event(A, B, SPARK), new Event(B, A, SPARK), new Event(A, null, WARD)), events);
        assertEquals(0, queue.size());
        queue.drain((a, b, p) -> fail("empty drain dispatched a cast"));
        assertTrue(queue.offer(A, C, SPARK));
        queue.drain(this::record);
        assertEquals(new Event(A, C, SPARK), events.getLast());
    }

    @Test void fullQueueRejectsNewWorkWithoutEvictingOrReservingKeys() {
        var single = new PassiveQueue(1);
        assertTrue(single.offer(A, B, SPARK));
        assertFalse(single.offer(B, C, WARD));
        single.drain(this::record);
        assertEquals(List.of(new Event(A, B, SPARK)), events);
        assertTrue(single.offer(B, C, WARD));
        assertEquals(1, single.dropped());
        single.clear();
        assertEquals(0, single.size());
        assertEquals(1, single.dropped());
    }

    @Test void nestedDrainAndOffersCannotReenterOrSpillIntoAnotherTick() {
        queue.offer(A, B, SPARK);
        queue.offer(C, A, WARD);
        queue.drain((a, b, p) -> {
            record(a, b, p);
            assertFalse(queue.offer(a, b, p));
            assertFalse(queue.offer(B, C, WARD));
            queue.drain((x, y, z) -> fail("recursive drain"));
        });
        assertEquals(List.of(new Event(A, B, SPARK), new Event(C, A, WARD)), events);
        assertEquals(4, queue.dropped());
        assertEquals(0, queue.size());
        assertTrue(queue.offer(B, C, WARD));
    }

    @Test void callbackCanForgetEitherEndpointWithoutInvalidatingUnrelatedIntents() {
        queue.offer(A, B, SPARK);
        queue.offer(B, A, SPARK);
        queue.offer(C, B, WARD);
        queue.offer(C, null, SPARK);
        queue.drain((a, b, p) -> {
            record(a, b, p);
            if (a.equals(A)) {
                queue.forget(B);
                assertEquals(1, queue.size());
            }
        });
        assertEquals(List.of(new Event(A, B, SPARK), new Event(C, null, SPARK)), events);
        assertEquals(0, queue.dropped());
        assertTrue(queue.offer(C, B, WARD));
    }

    @Test void clearingInsideCallbackKeepsGuardUntilDrainReturns() {
        queue.offer(A, B, SPARK);
        queue.offer(C, A, WARD);
        queue.drain((a, b, p) -> {
            record(a, b, p);
            queue.clear();
            assertFalse(queue.offer(A, C, WARD));
        });
        assertEquals(List.of(new Event(A, B, SPARK)), events);
        assertEquals(1, queue.dropped());
        assertEquals(0, queue.size());
        assertTrue(queue.offer(A, C, WARD));
    }

    @Test void handlerFailureIsCountedOnceAndDoesNotBlockLaterWork() {
        queue.offer(A, B, SPARK);
        queue.offer(B, C, WARD);
        queue.drain((a, b, p) -> {
            record(a, b, p);
            if (a.equals(A)) throw new IllegalStateException("cast already submitted");
        });
        queue.drain(this::record);
        assertEquals(List.of(new Event(A, B, SPARK), new Event(B, C, WARD)), events);
        assertEquals(1, queue.dropped());
        assertEquals(0, queue.size());
        assertTrue(queue.offer(A, B, SPARK));
    }

    @Test void retiringAPackDoesNotDropUnrelatedPassives() {
        queue.offer(A, B, SPARK);
        queue.offer(A, B, WARD);
        queue.clearSkills(java.util.Set.of("storm:bolt"));
        queue.drain(this::record);
        assertEquals(List.of(new Event(A, B, WARD)), events);
    }
}
