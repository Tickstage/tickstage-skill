package dev.tickstage.skill.core;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Immutable and shareable by casts, even across a registry reload. */
public record Skill(String id, String name, double range, int windupTicks, boolean interruptible,
                    int cooldownTicks, List<Action> release, Map<String, Double> cost) {
    public Skill(String id, String name, double range, int windupTicks, boolean interruptible,
                 int cooldownTicks, List<Action> release) {
        this(id, name, range, windupTicks, interruptible, cooldownTicks, release, Map.of());
    }

    private static final Pattern ID = Pattern.compile("[a-z][a-z0-9_.-]*(?::[a-z][a-z0-9_.-]*)?");

    public Skill {
        checkId(id);
        if (name.isBlank() || name.length() > 128) throw new IllegalArgumentException("Invalid name");
        checkRange(range);
        checkTicks(windupTicks, 0);
        checkTicks(cooldownTicks, 0);
        cost = Map.copyOf(cost);
        if (cost.size() > 16) throw new IllegalArgumentException("At most 16 resource costs");
        cost.forEach((resource, amount) -> {
            checkId(resource);
            if (!Double.isFinite(amount) || amount < 0) throw new IllegalArgumentException("Invalid cost");
        });
        release = List.copyOf(release);
        if (release.isEmpty() || release.size() > 64) throw new IllegalArgumentException("Expected 1..64 actions");
        if (steps(release) > 1024) throw new IllegalArgumentException("Expanded action count exceeds 1024");
    }

    private static int steps(List<Action> release) {
        int steps = 0;
        for (Action action : release) {
            steps += switch (action) {
                case Action.Area a -> a.limit() * a.effects().size();
                case Action.Repeat r -> r.count() * steps(r.effects());
                case Action.Projectile p -> 1 + (1 + p.spec().pierce()) * p.onHit().size();
                case Action.Chain c -> c.maxTargets() * c.effects().size();
                default -> 1;
            };
        }
        return steps;
    }

    public static void checkId(String id) {
        if (id.length() > 96 || !ID.matcher(id).matches()) throw new IllegalArgumentException("Invalid id: " + id);
    }

    static void checkRange(double value) {
        if (!(value > 0 && value <= 64)) throw new IllegalArgumentException("Range must be in (0,64]");
    }

    static void checkTicks(int ticks, int min) {
        if (ticks < min || ticks > 72000) throw new IllegalArgumentException("Invalid duration: " + ticks);
    }
}
