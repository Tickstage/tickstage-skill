package dev.tickstage.skill.core.control;

import dev.tickstage.skill.core.status.StatusInstance;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class ControlState {
    private record Key(UUID source, UUID target, String id) {
        Key(StatusInstance status) {
            this(status.source(), status.target(), status.definition().id());
        }
    }

    private static final class Actor {
        final Set<Key> involved = new HashSet<>();
        final EnumMap<Control, Integer> received = new EnumMap<>(Control.class);

        void add(StatusInstance status) {
            for (var control : status.definition().controls()) received.merge(control, 1, Integer::sum);
        }

        void remove(StatusInstance status) {
            for (var control : status.definition().controls())
                received.compute(control, (key, count) -> count == 1 ? null : count - 1);
        }
    }

    private final Map<Key, StatusInstance> active = new HashMap<>();
    private final Map<UUID, Actor> actors = new HashMap<>();
    private int movementCount;

    public int movementCount() { return movementCount; }

    private static boolean blocksMovement(StatusInstance status) {
        var controls = status.definition().controls();
        return controls.contains(Control.ROOT) || controls.contains(Control.STUN);
    }

    public int size() { return active.size(); }

    public boolean has(UUID actor, Control control) {
        var state = actors.get(actor);
        return state != null && state.received.containsKey(control);
    }

    public void changed(StatusInstance status) {
        var key = new Key(status);
        if (status.definition().controls().isEmpty()) {
            remove(key);
            return;
        }
        var previous = active.put(key, status);
        if (previous != null && previous.definition().controls().equals(status.definition().controls())) return;
        var target = actors.computeIfAbsent(key.target, ignored -> new Actor());
        if (previous == null) {
            target.involved.add(key);
            if (!key.source.equals(key.target))
                actors.computeIfAbsent(key.source, ignored -> new Actor()).involved.add(key);
        } else {
            target.remove(previous);
            if (blocksMovement(previous)) movementCount--;
        }
        target.add(status);
        if (blocksMovement(status)) movementCount++;
    }

    public void ended(StatusInstance status) {
        var key = new Key(status);
        if (active.get(key) == status) remove(key);
    }

    public void forget(UUID actor) {
        var state = actors.get(actor);
        if (state != null) for (var key : List.copyOf(state.involved)) remove(key);
    }

    public void clear() {
        active.clear();
        actors.clear();
        movementCount = 0;
    }

    private void remove(Key key) {
        var previous = active.remove(key);
        if (previous == null) return;
        actors.get(key.target).remove(previous);
        if (blocksMovement(previous)) movementCount--;
        unlink(key.target, key);
        if (!key.source.equals(key.target)) unlink(key.source, key);
    }

    private void unlink(UUID id, Key key) {
        var actor = actors.get(id);
        actor.involved.remove(key);
        if (actor.involved.isEmpty()) actors.remove(id);
    }
}
