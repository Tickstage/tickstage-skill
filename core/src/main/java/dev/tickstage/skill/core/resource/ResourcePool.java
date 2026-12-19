package dev.tickstage.skill.core.resource;

import dev.tickstage.skill.core.Skill;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * In-memory ledger. Only writes change the regeneration baseline, so frequent reads
 * cannot accumulate rounding error. The host controls eviction of permanent accounts.
 */
public final class ResourcePool implements ResourcePort {
    private record Key(UUID actor, String resource) {}
    private record Balance(double value, long at, long due) {}

    private Map<String, ResourceDefinition> definitions = Map.of();
    private final Map<Key, Balance> balances = new HashMap<>();
    private final TreeMap<Long, Set<Key>> deadlines = new TreeMap<>();
    // Only needed when an absent balance could mean either full or never initialized.
    private final Set<Key> initialized = new HashSet<>();
    private long clock;

    public ResourcePool(Map<String, ResourceDefinition> definitions) {
        reconfigure(definitions);
    }

    /** Keep the clock and regeneration baseline for identical definitions only. */
    public void reconfigure(Map<String, ResourceDefinition> definitions) {
        var next = Map.copyOf(definitions);
        next.keySet().forEach(Skill::checkId);
        if (this.definitions.equals(next)) return;
        var changed = new HashSet<>(this.definitions.keySet());
        changed.removeIf(id -> this.definitions.get(id).equals(next.get(id)));
        if (!changed.isEmpty()) {
            for (var key : balances.keySet().stream().filter(k -> changed.contains(k.resource)).toList())
                remove(key);
            initialized.removeIf(key -> changed.contains(key.resource));
        }
        this.definitions = next;
    }

    @Override
    public double amount(UUID actor, String resource, long now) {
        Objects.requireNonNull(actor);
        var definition = definition(resource);
        advance(now);
        return read(new Key(actor, resource), definition);
    }

    @Override
    public boolean canPay(UUID actor, Map<String, Double> cost, long now) {
        return purchase(actor, cost, now, false);
    }

    @Override
    public boolean pay(UUID actor, Map<String, Double> cost, long now) {
        return purchase(actor, cost, now, true);
    }

    private boolean purchase(UUID actor, Map<String, Double> cost, long now, boolean commit) {
        Objects.requireNonNull(actor);
        var snapshot = Map.copyOf(cost);
        for (var entry : snapshot.entrySet()) {
            definition(entry.getKey());
            double price = entry.getValue();
            if (!Double.isFinite(price) || price < 0) throw new IllegalArgumentException("Invalid cost");
        }
        advance(now);
        boolean affordable = true;
        var changes = commit ? new HashMap<Key, Double>() : null;
        for (var entry : snapshot.entrySet()) {
            var key = new Key(actor, entry.getKey());
            double remaining = read(key, definitions.get(key.resource)) - entry.getValue();
            if (remaining < 0) affordable = false;
            if (commit && entry.getValue() > 0) changes.put(key, remaining);
        }
        if (commit && affordable) changes.forEach((key, value) -> write(key, definitions.get(key.resource), value));
        return affordable;
    }

    @Override
    public double add(UUID actor, String resource, double delta, long now) {
        if (!Double.isFinite(delta)) throw new IllegalArgumentException("Invalid resource change");
        double current = amount(actor, resource, now);
        var definition = definitions.get(resource);
        double value = Math.clamp(current + delta, 0, definition.max());
        if (value != current) write(new Key(actor, resource), definition, value);
        return value;
    }

    private ResourceDefinition definition(String resource) {
        var definition = definitions.get(resource);
        if (definition == null) throw new IllegalArgumentException("Unknown resource: " + resource);
        return definition;
    }

    private double read(Key key, ResourceDefinition definition) {
        Balance balance = balances.get(key);
        if (balance == null) {
            if (definition.initial() < definition.max() && initialized.add(key)) {
                write(key, definition, definition.initial());
                return definition.initial();
            }
            return definition.max();
        }
        return Math.min(definition.max(), balance.value + (clock - balance.at) / 20d * definition.regenPerSecond());
    }

    private void write(Key key, ResourceDefinition definition, double value) {
        remove(key);
        if (value == definition.max()) return;
        long due = 0;
        if (definition.regenPerSecond() > 0) {
            double ticks = Math.ceil((definition.max() - value) / definition.regenPerSecond() * 20);
            if (ticks < Long.MAX_VALUE - clock) {
                due = clock + Math.max(1L, (long) ticks);
                deadlines.computeIfAbsent(due, ignored -> new HashSet<>()).add(key);
            }
        }
        balances.put(key, new Balance(value, clock, due));
    }

    private void remove(Key key) {
        Balance previous = balances.remove(key);
        if (previous == null || previous.due == 0) return;
        var bucket = deadlines.get(previous.due);
        bucket.remove(key);
        if (bucket.isEmpty()) deadlines.remove(previous.due);
    }

    private void advance(long now) {
        if (now < clock) throw new IllegalArgumentException("Resource clock moved backwards");
        if (now == clock) return;
        clock = now;
        while (!deadlines.isEmpty() && deadlines.firstKey() <= now) {
            for (var key : deadlines.pollFirstEntry().getValue()) balances.remove(key);
        }
    }

    @Override public void tick(long now) { advance(now); }

    @Override
    public void forget(UUID actor) {
        Objects.requireNonNull(actor);
        for (String resource : definitions.keySet()) {
            var key = new Key(actor, resource);
            remove(key);
            initialized.remove(key);
        }
    }

    @Override
    public void clear() {
        balances.clear();
        deadlines.clear();
        initialized.clear();
        clock = 0;
    }

    int trackedBalances() { return balances.size(); }
    int scheduledTicks() { return deadlines.size(); }
}
