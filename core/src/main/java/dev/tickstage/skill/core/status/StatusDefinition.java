package dev.tickstage.skill.core.status;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.combat.Modifier;

import java.util.List;
import java.util.Objects;

/** Immutable per-stack modifiers and optional damage actions. A zero interval disables pulses. */
public record StatusDefinition(String id, int durationTicks, int maxStacks, Refresh refresh,
                               List<Modifier> modifiers, int intervalTicks,
                               Action.Damage periodic, Action.Damage onFull) {
    public enum Refresh { RESET, EXTEND, KEEP }

    public StatusDefinition {
        Skill.checkId(id);
        if (durationTicks < 1 || durationTicks > 72000)
            throw new IllegalArgumentException("Expected 1..72000 status ticks");
        checkStacks(maxStacks);
        Objects.requireNonNull(refresh);
        modifiers = List.copyOf(modifiers);
        if (modifiers.size() > 64) throw new IllegalArgumentException("Expected at most 64 modifiers");
        if (periodic == null ? intervalTicks != 0 : intervalTicks < 1 || intervalTicks > 72000)
            throw new IllegalArgumentException("Expected interval 1..72000 with periodic damage, 0 otherwise");
    }

    static void checkStacks(int stacks) {
        if (stacks < 1 || stacks > 1024) throw new IllegalArgumentException("Expected 1..1024 stacks");
    }
}
