package dev.tickstage.skill.core;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BiConsumer;

/**
 * One input per actor, dispatched once on the first tick after recovery.
 * The host advances this after the engine and combo clocks, then rechecks the input
 * against the live world. No targets, resource reservations or casts are retained here.
 */
public final class RecoveryBuffer<T> {
    public static final int MAX_TICKS = 10;

    private record Entry<T>(long due, T input) {}
    private final Map<UUID, Entry<T>> pending = new HashMap<>();
    private final Map<Long, Map<UUID, Entry<T>>> deadlines = new HashMap<>();
    private long now;
    private boolean draining;

    public int size() { return pending.size(); }

    /** A later eligible keypress replaces the previous intent. Other rejections leave it intact. */
    public boolean offer(UUID actor, T input, CastResult result, long remaining, int window) {
        Objects.requireNonNull(actor);
        Objects.requireNonNull(input);
        if (window < 0 || window > MAX_TICKS) throw new IllegalArgumentException("Invalid recovery buffer");
        if (result != CastResult.RECOVERING || remaining < 1 || remaining > window) return false;
        forget(actor);
        var entry = new Entry<>(now + remaining, input);
        pending.put(actor, entry);
        deadlines.computeIfAbsent(entry.due, ignored -> new LinkedHashMap<>()).put(actor, entry);
        return true;
    }

    public void forget(UUID actor) {
        var entry = pending.remove(actor);
        if (entry == null) return;
        // The current bucket is detached during dispatch. A callback can still invalidate this entry.
        var bucket = deadlines.get(entry.due);
        if (bucket != null) {
            bucket.remove(actor);
            if (bucket.isEmpty()) deadlines.remove(entry.due);
        }
    }

    public void removeIf(java.util.function.Predicate<T> test) {
        for (var actor : java.util.List.copyOf(pending.keySet())) {
            var entry = pending.get(actor);
            if (entry != null && test.test(entry.input())) forget(actor);
        }
    }

    public void clear() {
        deadlines.clear();
        pending.clear();
    }

    public void tick(BiConsumer<UUID, T> replay) {
        if (draining) return;
        var due = deadlines.remove(++now);
        if (due == null) return;
        draining = true;
        try {
            for (var pair : due.entrySet()) {
                if (pending.remove(pair.getKey(), pair.getValue()))
                    replay.accept(pair.getKey(), pair.getValue().input);
            }
        } finally {
            // A failed host callback must not strand expired intents.
            for (var pair : due.entrySet()) pending.remove(pair.getKey(), pair.getValue());
            draining = false;
        }
    }
}
