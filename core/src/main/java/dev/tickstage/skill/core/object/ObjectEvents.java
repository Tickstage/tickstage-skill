package dev.tickstage.skill.core.object;

import java.util.ArrayDeque;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Bounded engine-thread observation queue. Each object keeps its own notifications, including
 * coincident events. Gameplay transitions never depend on a subscriber or on queue capacity.
 */
public final class ObjectEvents implements Consumer<ObjectEvent> {
    private final ArrayDeque<ObjectEvent> pending = new ArrayDeque<>();
    private final int capacity;
    private boolean draining;
    private long dropped;
    private long epoch;

    public ObjectEvents(int capacity) {
        if (capacity < 0) throw new IllegalArgumentException("Negative event capacity");
        this.capacity = capacity;
    }

    @Override public void accept(ObjectEvent event) {
        Objects.requireNonNull(event);
        if (pending.size() >= capacity) dropped++;
        else pending.addLast(event);
    }

    public int size() { return pending.size(); }

    /** Only events rejected for lack of capacity count. Explicit cleanup does not. */
    public long dropped() { return dropped; }

    public void clear() {
        pending.clear();
        epoch++;
    }

    /**
     * Attempt up to budget events present on entry. Events added by the observer wait for the
     * next drain. Exceptions propagate after removing the failed event and restoring the guard.
     */
    public int drain(int budget, Consumer<ObjectEvent> sink) {
        if (budget < 0) throw new IllegalArgumentException("Negative event budget");
        Objects.requireNonNull(sink);
        if (draining || budget == 0 || pending.isEmpty()) return 0;
        int limit = Math.min(budget, pending.size());
        long start = epoch;
        draining = true;
        try {
            int attempts = 0;
            while (attempts < limit && start == epoch) {
                sink.accept(pending.removeFirst());
                attempts++;
            }
            return attempts;
        } finally {
            draining = false;
        }
    }
}
