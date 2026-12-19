package dev.tickstage.skill.core.object;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ObjectEventsTest {
    private final UUID owner = UUID.randomUUID();

    private ObjectEvent event(long id) {
        return new ObjectEvent(2, id, owner, "swords", ObjectEvent.Kind.SPAWNED, "hover", null);
    }

    @Test void boundedQueueKeepsIndividualSameTickNotificationsInOrder() {
        var queue = new ObjectEvents(12);
        for (long id = 1; id <= 13; id++) queue.accept(event(id));
        assertEquals(1, queue.dropped());
        var seen = new ArrayList<ObjectEvent>();
        assertEquals(0, queue.drain(0, seen::add));
        assertEquals(3, queue.drain(3, seen::add));
        assertEquals(9, queue.size());
        assertEquals(9, queue.drain(Integer.MAX_VALUE, seen::add));
        for (int i = 0; i < 12; i++) assertEquals(event(i + 1), seen.get(i));
        assertEquals(0, queue.size());
    }

    @Test void observerCannotRecurseOrConsumeItsOwnEventsInTheSamePass() {
        var queue = new ObjectEvents(3);
        queue.accept(event(1));
        queue.accept(event(2));
        var seen = new ArrayList<ObjectEvent>();
        assertEquals(2, queue.drain(10, next -> {
            seen.add(next);
            queue.accept(event(next.objectId() + 2));
            assertEquals(0, queue.drain(1, ignored -> fail()));
        }));
        assertEquals(List.of(event(1), event(2)), seen);
        assertEquals(2, queue.size());
        assertEquals(1, queue.drain(10, next -> {
            queue.clear();
            queue.accept(event(5));
        }));
        assertEquals(1, queue.drain(10, seen::add));
        assertEquals(event(5), seen.getLast());
        assertEquals(0, queue.dropped());
    }

    @Test void failureDoesNotWedgeQueueAndDisabledQueueRetainsNothing() {
        var queue = new ObjectEvents(2);
        queue.accept(event(1));
        queue.accept(event(2));
        assertThrows(IllegalStateException.class, () -> queue.drain(2, next -> { throw new IllegalStateException(); }));
        assertEquals(1, queue.drain(2, next -> assertEquals(event(2), next)));
        var disabled = new ObjectEvents(0);
        disabled.accept(event(1));
        assertEquals(1, disabled.dropped());
        assertEquals(0, disabled.size());
        assertThrows(IllegalArgumentException.class, () -> new ObjectEvents(-1));
        assertThrows(IllegalArgumentException.class, () -> queue.drain(-1, ignored -> {}));
    }
}
