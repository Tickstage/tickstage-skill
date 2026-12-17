package dev.tickstage.skill.core.combat;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Engine-thread only. Only modifiers are cached, never the world's live value. */
public final class Attributes {
    @FunctionalInterface
    public interface Base {
        double get(UUID actor, String key);
    }

    private final Base base;
    private final Map<UUID, State> actors = new HashMap<>();

    public Attributes(Base base) {
        this.base = Objects.requireNonNull(base);
    }

    /** Returns (live base + sum of additions) times the product of all multipliers. */
    public double get(UUID actor, String key) {
        Objects.requireNonNull(actor);
        Objects.requireNonNull(key);
        double value = finite(base.get(actor, key));
        return apply(value, total(actor, key));
    }

    /** One live base read with the same aggregation and rounding as ordinary formula evaluation. */
    public record Reading(double base, double addition, double multiplier, double value) {}

    public Reading inspect(UUID actor, String key) {
        Objects.requireNonNull(actor);
        Objects.requireNonNull(key);
        double value = finite(base.get(actor, key));
        var total = total(actor, key);
        return total == null ? new Reading(value, 0, 1, value)
                : new Reading(value, total.add(), total.multiplier(), apply(value, total));
    }

    private Modifier total(UUID actor, String key) {
        State state = actors.get(actor);
        return state == null ? null : state.totals.computeIfAbsent(key, state::combine);
    }

    private static double apply(double value, Modifier total) {
        return total == null ? value : finite((value + total.add()) * total.multiplier());
    }

    /**
     * A nonblank source owns one group. Repeated keys stack within and across groups.
     * Replacing a group is atomic, and an empty list removes it.
     */
    public void replace(UUID actor, String source, List<Modifier> modifiers) {
        checkSource(actor, source);
        var copy = List.copyOf(modifiers);
        if (copy.isEmpty()) {
            remove(actor, source);
            return;
        }
        State state = actors.computeIfAbsent(actor, ignored -> new State());
        state.sources.put(source, copy);
        state.totals.clear();
    }

    public void remove(UUID actor, String source) {
        checkSource(actor, source);
        State state = actors.get(actor);
        if (state == null || state.sources.remove(source) == null) return;
        if (state.sources.isEmpty()) actors.remove(actor);
        else state.totals.clear();
    }

    public void clearActor(UUID actor) {
        actors.remove(Objects.requireNonNull(actor));
    }

    public void clear() {
        actors.clear();
    }

    private static void checkSource(UUID actor, String source) {
        Objects.requireNonNull(actor);
        if (source.isBlank()) throw new IllegalArgumentException("Empty modifier source");
    }

    private static double finite(double value) {
        if (!Double.isFinite(value)) throw new ArithmeticException("Non-finite attribute");
        return value;
    }

    private static final class State {
        // Stable iteration order keeps floating point aggregation reproducible.
        final Map<String, List<Modifier>> sources = new LinkedHashMap<>();
        final Map<String, Modifier> totals = new HashMap<>();

        Modifier combine(String key) {
            double add = 0;
            double multiplier = 1;
            boolean found = false;
            for (var group : sources.values()) {
                for (Modifier modifier : group) {
                    if (!modifier.key().equals(key)) continue;
                    found = true;
                    add += modifier.add();
                    multiplier *= modifier.multiplier();
                }
            }
            return found ? new Modifier(key, finite(add), finite(multiplier)) : null;
        }
    }
}
