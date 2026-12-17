package dev.tickstage.skill.core;

import java.util.List;
import java.util.regex.Pattern;

/** Immutable and shareable by casts, even across a registry reload. */
public record Skill(String id, String name, double range, int windupTicks, boolean interruptible,
                    int cooldownTicks, List<Action> release) {
    private static final Pattern ID = Pattern.compile("[a-z][a-z0-9_.-]*(?::[a-z][a-z0-9_.-]*)?");

    public Skill {
        checkId(id);
        if (name.isBlank() || name.length() > 128) throw new IllegalArgumentException("Invalid name");
        checkRange(range);
        checkTicks(windupTicks, 0);
        checkTicks(cooldownTicks, 0);
        release = List.copyOf(release);
        if (release.isEmpty() || release.size() > 64) throw new IllegalArgumentException("Expected 1..64 actions");
        int steps = 0;
        for (Action action : release) {
            steps += switch (action) {
                case Action.Repeat r -> r.count() * r.effects().size();
                case Action.Chain c -> c.maxTargets() * c.effects().size();
                default -> 1;
            };
        }
        if (steps > 1024) throw new IllegalArgumentException("Expanded action count exceeds 1024");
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
