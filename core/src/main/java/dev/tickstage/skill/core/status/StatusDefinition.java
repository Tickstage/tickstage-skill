package dev.tickstage.skill.core.status;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.combat.Modifier;
import dev.tickstage.skill.core.control.Control;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Immutable per-stack modifiers and optional damage actions. A zero interval disables pulses. */
public record StatusDefinition(String id, int durationTicks, int maxStacks, Refresh refresh,
                               List<Modifier> modifiers, int intervalTicks,
                               Action.Damage periodic, Action.Damage onFull, Set<Control> controls) {
    public enum Refresh { RESET, EXTEND, KEEP }

    public StatusDefinition(String id, int durationTicks, int maxStacks, Refresh refresh,
                            List<Modifier> modifiers, int intervalTicks,
                            Action.Damage periodic, Action.Damage onFull) {
        this(id, durationTicks, maxStacks, refresh, modifiers, intervalTicks, periodic, onFull, Set.of());
    }

    public StatusDefinition {
        Skill.checkId(id);
        if (durationTicks < 1 || durationTicks > 72000)
            throw new IllegalArgumentException("Expected 1..72000 status ticks");
        checkStacks(maxStacks);
        Objects.requireNonNull(refresh);
        modifiers = List.copyOf(modifiers);
        controls = Set.copyOf(controls);
        if (modifiers.size() > 64) throw new IllegalArgumentException("Expected at most 64 modifiers");
        if (hasCallbacks(periodic) || hasCallbacks(onFull))
            throw new IllegalArgumentException("Status damage does not support follow-up actions");
        if (periodic == null ? intervalTicks != 0 : intervalTicks < 1 || intervalTicks > 72000)
            throw new IllegalArgumentException("Expected interval 1..72000 with periodic damage, 0 otherwise");
    }

    private static boolean hasCallbacks(Action.Damage hit) {
        return hit != null && (hit.lifeSteal() > 0 || !hit.onDamage().isEmpty());
    }

    static void checkStacks(int stacks) {
        if (stacks < 1 || stacks > 1024) throw new IllegalArgumentException("Expected 1..1024 stacks");
    }
}
