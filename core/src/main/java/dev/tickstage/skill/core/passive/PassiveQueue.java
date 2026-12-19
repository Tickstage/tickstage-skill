package dev.tickstage.skill.core.passive;

import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.UUID;

/** Single-threaded. The host drains once per tick, before collecting that tick's new events. */
public final class PassiveQueue {
    @FunctionalInterface
    public interface Handler {
        /** The counterpart can be absent. The host resolves the skill and chooses its target. */
        void cast(UUID actor, UUID other, Passive passive);
    }

    private record Key(UUID actor, String passiveId) {}
    private record Intent(UUID other, Passive passive) {}

    private final int capacity;
    private final LinkedHashMap<Key, Intent> pending = new LinkedHashMap<>();
    private boolean draining;
    private long dropped;

    public PassiveQueue(int capacity) {
        if (capacity < 0) throw new IllegalArgumentException("Expected non-negative queue capacity");
        this.capacity = capacity;
    }

    public int size() { return pending.size(); }

    /** Lifetime count of rejected offers and failed handler calls. Explicit cleanup is excluded. */
    public long dropped() { return dropped; }

    /** First event wins for each actor and passive ID until the next drain. */
    public boolean offer(UUID actor, UUID other, Passive passive) {
        Objects.requireNonNull(actor);
        Objects.requireNonNull(passive);
        if (draining || pending.size() >= capacity
                || pending.putIfAbsent(new Key(actor, passive.id()), new Intent(other, passive)) != null) {
            dropped++;
            return false;
        }
        return true;
    }

    /** Remove each item before dispatch so callbacks may forget either endpoint or clear the rest. */
    public void drain(Handler handler) {
        if (draining || pending.isEmpty()) return;
        Objects.requireNonNull(handler);
        draining = true;
        try {
            while (!pending.isEmpty()) {
                var entry = pending.pollFirstEntry();
                var intent = entry.getValue();
                try {
                    handler.cast(entry.getKey().actor, intent.other, intent.passive);
                } catch (RuntimeException error) {
                    // The cast may already have taken effect. Never retry it.
                    dropped++;
                }
            }
        } finally {
            draining = false;
        }
    }

    public void forget(UUID entity) {
        Objects.requireNonNull(entity);
        if (pending.isEmpty()) return;
        pending.entrySet().removeIf(entry ->
                entity.equals(entry.getKey().actor) || entity.equals(entry.getValue().other));
    }

    public void clearSkills(java.util.Set<String> skills) {
        pending.values().removeIf(intent -> skills.contains(intent.passive().skillId()));
    }

    public void clear() {
        pending.clear();
    }
}
