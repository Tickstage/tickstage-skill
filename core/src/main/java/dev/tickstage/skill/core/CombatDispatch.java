package dev.tickstage.skill.core;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * Synchronous dispatch boundary, shared by active casts and detached effects.
 * Removal callbacks may run before the world changes its answer to active(actor).
 * Remember the invalidations only until this outermost call returns.
 */
final class CombatDispatch {
    private final Set<UUID> removed = new HashSet<>();
    private int depth;
    private boolean closed;

    void close() { closed = true; }
    boolean closed() { return closed; }

    boolean busy() { return depth != 0; }

    void enter() { depth++; }

    void leave() {
        if (--depth == 0 && !removed.isEmpty()) removed.clear();
    }

    void detach(UUID actor) { removed.add(actor); }

    boolean current(UUID actor) { return !closed && (removed.isEmpty() || !removed.contains(actor)); }

    boolean current(UUID caster, UUID origin, UUID target) {
        return !closed && (removed.isEmpty() || !removed.contains(caster) && !removed.contains(origin) && !removed.contains(target));
    }
}
