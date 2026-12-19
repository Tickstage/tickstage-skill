package dev.tickstage.skill.core.combo;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/** Single-threaded, driven once per host tick. Only accepted casts advance a combo. */
public final class ComboEngine {
    private record Key(UUID actor, String id) {}
    private record Progress(Combo combo, int nextIndex, long expiresAt) {}

    private final Map<UUID, Map<String, Progress>> players = new HashMap<>();
    private final Map<Long, Set<Key>> expiring = new HashMap<>();
    private final Set<Key> accepted = new HashSet<>();
    private long now;
    private int size;
    private UUID triggering;
    private boolean cancelled;

    /** Number of unfinished combos, excluding same-tick input guards. */
    public int size() { return size; }

    public String next(UUID actor, Combo combo) {
        return combo.steps().get(index(Objects.requireNonNull(actor), combo)).skillId();
    }

    /** Index of the current step if it will still be valid after the delay.
     * Returns -1 on expiry, even when the first step has the same skill ID. */
    public int pendingStep(UUID actor, Combo combo, long delayTicks) {
        if (delayTicks < 0) throw new IllegalArgumentException("Negative input delay");
        var progress = players.getOrDefault(Objects.requireNonNull(actor), Map.of()).get(combo.id());
        if (progress == null || !progress.combo.equals(combo)) return 0;
        return delayTicks < progress.expiresAt - now ? progress.nextIndex : -1;
    }

    private int index(UUID actor, Combo combo) {
        return pendingStep(actor, combo, 0);
    }

    /**
     * Reject recursive dispatch and duplicate successes for this player and combo in the same tick.
     * A failed cast can be retried without extending the window. Forget and clear from a callback
     * invalidate the pending advancement without changing the outcome of the cast itself.
     */
    public boolean trigger(UUID actor, Combo combo, Predicate<String> cast) {
        Key key = new Key(Objects.requireNonNull(actor), combo.id());
        if (triggering != null || accepted.contains(key)) return false;
        int index = index(actor, combo);
        var step = combo.steps().get(index);
        triggering = actor;
        cancelled = false;
        try {
            if (!cast.test(step.skillId())) return false;
            if (cancelled) return true;
            accepted.add(key);
            var combos = players.computeIfAbsent(actor, ignored -> new HashMap<>());
            var previous = combos.remove(combo.id());
            if (previous != null) unschedule(key, previous);
            if (index + 1 == combo.steps().size()) {
                if (combos.isEmpty()) players.remove(actor);
            } else {
                long expiry = now + step.windowTicks() + 1;
                combos.put(combo.id(), new Progress(combo, index + 1, expiry));
                expiring.computeIfAbsent(expiry, ignored -> new HashSet<>()).add(key);
                size++;
            }
            return true;
        } finally {
            triggering = null;
        }
    }

    public void tick() {
        if (triggering != null) return;
        accepted.clear();
        var due = expiring.remove(++now);
        if (due == null) return;
        for (Key key : due) {
            var combos = players.get(key.actor);
            combos.remove(key.id);
            if (combos.isEmpty()) players.remove(key.actor);
            size--;
        }
    }

    private void unschedule(Key key, Progress progress) {
        var bucket = expiring.get(progress.expiresAt);
        bucket.remove(key);
        if (bucket.isEmpty()) expiring.remove(progress.expiresAt);
        size--;
    }

    public void forget(UUID actor) {
        if (Objects.requireNonNull(actor).equals(triggering)) cancelled = true;
        accepted.removeIf(key -> key.actor.equals(actor));
        var combos = players.remove(actor);
        if (combos != null) combos.forEach((id, progress) -> unschedule(new Key(actor, id), progress));
    }

    /** Called at a tick boundary when a pack is retired. */
    public void clearCombos(Set<String> ids) {
        if (ids.isEmpty()) return;
        accepted.removeIf(key -> ids.contains(key.id));
        players.entrySet().removeIf(player -> {
            var values = player.getValue();
            values.entrySet().removeIf(entry -> {
                if (!ids.contains(entry.getKey())) return false;
                unschedule(new Key(player.getKey(), entry.getKey()), entry.getValue());
                return true;
            });
            return values.isEmpty();
        });
    }

    public void clear() {
        if (triggering != null) cancelled = true;
        players.clear();
        expiring.clear();
        accepted.clear();
        size = 0;
    }
}
