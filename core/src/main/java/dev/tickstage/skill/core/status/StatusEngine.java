package dev.tickstage.skill.core.status;

import dev.tickstage.skill.core.Action;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.Set;

/**
 * Single-threaded. Listeners can remove, forget or close synchronously. Recursive apply and tick
 * are rejected. A pulse due on the last tick runs before the instance ends.
 */
public final class StatusEngine implements AutoCloseable {
    public interface Listener {
        /** Replace this source's contribution on the target. */
        void changed(StatusInstance status);
        void ended(StatusInstance status);
        /** The host evaluates the formula and scales periodic damage by stacks. */
        void damage(StatusInstance status, Action.Damage damage, boolean periodic);
        default void full(StatusInstance status) {}
        default void onError(StatusInstance status, RuntimeException error) {
            System.getLogger(StatusEngine.class.getName()).log(System.Logger.Level.WARNING,
                    "Status " + status.definition().id() + " failed for " + status.target(), error);
        }
    }

    private record Key(UUID source, UUID target, String id) {
        boolean involves(UUID actor) { return source.equals(actor) || target.equals(actor); }
    }

    private static final class Entry {
        final Key key;
        StatusInstance status;
        String skill;
        long pulse;
        long due;

        Entry(Key key, long pulse) {
            this.key = key;
            this.pulse = pulse;
        }
    }

    private final Listener listener;
    private final Map<Key, Entry> active = new HashMap<>();
    private final Map<UUID, LinkedHashSet<Entry>> byActor = new HashMap<>();
    private final Map<Long, LinkedHashSet<Entry>> schedule = new HashMap<>();
    private long now;
    private int pending;
    private boolean closed;
    private boolean dispatching;
    private Key replacing;

    public StatusEngine(Listener listener) { this.listener = Objects.requireNonNull(listener); }

    public long currentTick() { return now; }
    public int size() { return active.size(); }
    public int pendingTasks() { return pending; }

    public boolean current(StatusInstance status) {
        var entry = active.get(new Key(status.source(), status.target(), status.definition().id()));
        return entry != null && entry.status == status;
    }

    public int stacks(UUID source, UUID target, String id) {
        var entry = active.get(new Key(source, target, id));
        return entry == null ? 0 : entry.status.stacks();
    }

    /** Returns true if the instance is still active after callbacks. Refresh preserves pulse cadence. */
    public boolean apply(UUID source, UUID target, StatusDefinition definition, int stacks) {
        return apply(source, target, definition, stacks, 0);
    }

    public boolean apply(UUID source, UUID target, StatusDefinition definition, int stacks, long castId) {
        return apply(source, target, definition, stacks, castId, null);
    }

    public boolean apply(UUID source, UUID target, StatusDefinition definition, int stacks, long castId, String skill) {
        if (closed || dispatching) return false;
        StatusDefinition.checkStacks(stacks);
        Key key = new Key(Objects.requireNonNull(source), Objects.requireNonNull(target), definition.id());
        dispatching = true;
        try {
            Entry entry = active.get(key);
            if (entry != null && !entry.status.definition().equals(definition)) {
                // Removal during the old definition's cleanup also cancels its replacement.
                replacing = key;
                end(entry);
                if (closed || replacing == null) return false;
                replacing = null;
                entry = null;
            }
            int previous = 0;
            long expires = now + definition.durationTicks();
            if (entry == null) {
                entry = new Entry(key, definition.periodic() == null ? Long.MAX_VALUE : now + definition.intervalTicks());
                active.put(key, entry);
                byActor.computeIfAbsent(source, ignored -> new LinkedHashSet<>()).add(entry);
                byActor.computeIfAbsent(target, ignored -> new LinkedHashSet<>()).add(entry);
            } else {
                previous = entry.status.stacks();
                expires = switch (definition.refresh()) {
                    case RESET -> expires;
                    case KEEP -> entry.status.expiresAt();
                    case EXTEND -> Math.addExact(entry.status.expiresAt(), definition.durationTicks());
                };
                unschedule(entry);
            }
            int count = Math.min(definition.maxStacks(), previous + stacks);
            var status = new StatusInstance(source, target, definition, count, expires, castId);
            entry.status = status;
            entry.skill = skill; // A refresh changes the origin, just like status.castId().
            schedule(entry);
            try {
                listener.changed(status);
                if (current(status) && previous < definition.maxStacks() && count == definition.maxStacks()) {
                    listener.full(status);
                    if (current(status) && definition.onFull() != null)
                        listener.damage(status, definition.onFull(), false);
                }
            } catch (RuntimeException error) {
                end(entry);
                report(status, error);
            }
            return current(status);
        } finally {
            replacing = null;
            dispatching = false;
        }
    }

    public void tick() {
        if (closed || dispatching) return;
        dispatching = true;
        try {
            var due = schedule.get(++now);
            while (!closed && due != null && !due.isEmpty()) {
                var entry = due.removeFirst();
                pending--;
                entry.due = 0;
                var status = entry.status;
                if (entry.pulse == now) {
                    try {
                        listener.damage(status, status.definition().periodic(), true);
                    } catch (RuntimeException error) {
                        end(entry);
                        report(status, error);
                        continue;
                    }
                    if (!current(status)) continue;
                    entry.pulse += status.definition().intervalTicks();
                }
                if (status.expiresAt() == now) end(entry);
                else schedule(entry);
            }
            schedule.remove(now);
        } finally {
            dispatching = false;
        }
    }

    public boolean remove(UUID source, UUID target, String id) {
        var key = new Key(source, target, id);
        if (key.equals(replacing)) {
            replacing = null;
            return true;
        }
        var entry = active.get(key);
        if (entry == null) return false;
        end(entry);
        return true;
    }

    public int clearSkills(Set<String> ids) {
        var selected = active.values().stream().filter(e -> e.skill != null && ids.contains(e.skill)).toList();
        selected.forEach(this::end);
        return selected.size();
    }

    public void forget(UUID actor) {
        if (replacing != null && replacing.involves(actor)) replacing = null;
        var entries = byActor.get(actor);
        if (entries != null) for (var entry : List.copyOf(entries)) end(entry);
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        for (var entry : List.copyOf(active.values())) end(entry);
    }

    private void schedule(Entry entry) {
        entry.due = Math.min(entry.pulse, entry.status.expiresAt());
        schedule.computeIfAbsent(entry.due, ignored -> new LinkedHashSet<>()).add(entry);
        pending++;
    }

    private void unschedule(Entry entry) {
        if (entry.due == 0) return;
        var bucket = schedule.get(entry.due);
        bucket.remove(entry);
        if (bucket.isEmpty()) schedule.remove(entry.due);
        pending--;
        entry.due = 0;
    }

    private void unindex(UUID actor, Entry entry) {
        var entries = byActor.get(actor);
        entries.remove(entry);
        if (entries.isEmpty()) byActor.remove(actor);
    }

    private void end(Entry entry) {
        if (!active.remove(entry.key, entry)) return;
        unschedule(entry);
        unindex(entry.key.source, entry);
        if (!entry.key.target.equals(entry.key.source)) unindex(entry.key.target, entry);
        boolean outer = dispatching;
        dispatching = true;
        try {
            listener.ended(entry.status);
        } catch (RuntimeException error) {
            report(entry.status, error);
        } finally {
            dispatching = outer;
        }
    }

    private void report(StatusInstance status, RuntimeException error) {
        try {
            listener.onError(status, error);
        } catch (RuntimeException ignored) {
            // Diagnostics must not stop the remaining callbacks in this tick.
        }
    }
}
