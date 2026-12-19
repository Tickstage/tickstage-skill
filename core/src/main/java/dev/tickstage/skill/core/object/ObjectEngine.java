package dev.tickstage.skill.core.object;

import dev.tickstage.skill.core.variable.Variables;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Consumer;

import static dev.tickstage.skill.core.object.ObjectEvent.Kind;

/**
 * Single-threaded, independent of the cast that spawned a group. Batch mutations complete before
 * listener delivery. Reentrant cleanup is immediate and its notifications follow the current batch.
 * The callback may not advance time, issue commands or spawn further objects.
 */
public final class ObjectEngine implements AutoCloseable {
    private static final class Instance {
        final long id, created, expires;
        final UUID owner;
        final ObjectSpec spec;
        final Variables frame;
        String state;

        Instance(long id, UUID owner, ObjectSpec spec, long now, Variables frame) {
            this.id = id;
            this.owner = owner;
            this.spec = spec;
            this.created = now;
            this.expires = now + spec.lifetimeTicks();
            this.frame = frame;
            this.state = spec.initial();
        }

        String transition(String group, String verb) {
            if (!spec.group().equals(group)) return null;
            String next = spec.verbs().get(verb);
            return state.equals(next) ? null : next;
        }
    }

    private final int maxObjects, maxPerOwner;
    private final Consumer<ObjectEvent> listener;
    private final Map<Long, Instance> active = new LinkedHashMap<>();
    private final Map<UUID, LinkedHashSet<Instance>> byOwner = new HashMap<>();
    private final TreeSet<Instance> deadlines = new TreeSet<>(Comparator
            .comparingLong((Instance i) -> i.expires).thenComparingLong(i -> i.id));
    private final ArrayDeque<ObjectEvent> notifications = new ArrayDeque<>();
    private long now, lastId;
    private boolean delivering, closed;

    public ObjectEngine(int maxObjects, int maxPerOwner, Consumer<ObjectEvent> listener) {
        if (maxObjects < 0 || maxPerOwner < 0) throw new IllegalArgumentException("Negative object capacity");
        this.maxObjects = maxObjects;
        this.maxPerOwner = maxPerOwner;
        this.listener = Objects.requireNonNull(listener);
    }

    public long currentTick() { return now; }
    public int size() { return active.size(); }

    public int size(UUID owner) {
        var owned = byOwner.get(owner);
        return owned == null ? 0 : owned.size();
    }

    public int count(UUID owner, String group) {
        var owned = byOwner.get(owner);
        if (owned == null) return 0;
        int count = 0;
        for (var item : owned) if (item.spec.group().equals(group)) count++;
        return count;
    }

    public List<ObjectSnapshot> snapshots(UUID owner, String group) {
        var owned = byOwner.get(owner);
        if (owned == null) return List.of();
        var result = new ArrayList<ObjectSnapshot>();
        for (var item : owned) {
            if (item.spec.group().equals(group))
                result.add(new ObjectSnapshot(item.id, owner, group, item.state, item.created, item.expires,
                        item.frame.castSnapshot(), item.frame.objectSnapshot()));
        }
        return List.copyOf(result);
    }

    public boolean canSpawn(UUID owner, int count) {
        return !closed && !delivering && owner != null && count > 0 && count <= maxObjects - size()
                && count <= maxPerOwner - size(owner) && count <= Long.MAX_VALUE - lastId;
    }

    public boolean spawn(UUID owner, ObjectSpec spec, int count) {
        return spawn(owner, spec, count, new Variables());
    }

    /** All or nothing. Values are immutable snapshots, never references to a mutable cast context. */
    public boolean spawn(UUID owner, ObjectSpec spec, int count, Map<String, Double> values) {
        if (!canSpawn(owner, count)) return false;
        return spawn(owner, spec, count, Variables.forObject(new Variables.Owner(), values));
    }

    /** Cast variables are captured by value. Object variables start empty on each new instance. */
    public boolean spawn(UUID owner, ObjectSpec spec, int count, Variables variables) {
        if (!canSpawn(owner, count)) return false;
        Objects.requireNonNull(spec);
        Objects.requireNonNull(variables);
        var owned = byOwner.computeIfAbsent(owner, ignored -> new LinkedHashSet<>());
        for (int i = 0; i < count; i++) {
            var item = new Instance(++lastId, owner, spec, now, variables.forObject());
            active.put(item.id, item);
            owned.add(item);
            deadlines.add(item);
            notifyLater(item, Kind.SPAWNED, null);
        }
        deliver();
        return true;
    }

    /** Address a single live instance without exposing its mutable frame to callers. */
    public boolean add(UUID owner, long objectId, Variables.Key key, double value) {
        var item = active.get(objectId);
        if (delivering || item == null || !item.owner.equals(owner) || key.scope() != Variables.Scope.OBJECT)
            return false;
        item.frame.add(key, value);
        return true;
    }

    public boolean canCommand(UUID owner, String group, String verb) {
        var owned = byOwner.get(owner);
        if (closed || delivering || owned == null) return false;
        for (var item : owned) if (item.transition(group, verb) != null) return true;
        return false;
    }

    /** Returns the number of actual changes. Missing verbs and repeating the current state are no-ops. */
    public int command(UUID owner, String group, String verb) {
        var owned = byOwner.get(owner);
        if (closed || delivering || owned == null) return 0;
        int changed = 0;
        for (var item : owned) {
            String next = item.transition(group, verb);
            if (next == null) continue;
            item.state = next;
            notifyLater(item, Kind.STATE_CHANGED, verb);
            changed++;
        }
        deliver();
        return changed;
    }

    public void tick() {
        if (closed || delivering) return;
        now++;
        while (!deadlines.isEmpty() && deadlines.first().expires <= now)
            terminate(deadlines.first(), Kind.EXPIRED);
        deliver();
    }

    public boolean dissolve(UUID owner, long objectId) {
        var item = active.get(objectId);
        if (item == null || !item.owner.equals(owner)) return false;
        terminate(item, Kind.DISSOLVED);
        deliver();
        return true;
    }

    public void detach(UUID owner) {
        var owned = byOwner.get(owner);
        if (owned == null) return;
        while (!owned.isEmpty()) terminate(owned.getFirst(), Kind.DISSOLVED);
        deliver();
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        for (var item : active.values()) notifyLater(item, Kind.DISSOLVED, null);
        active.clear();
        byOwner.clear();
        deadlines.clear();
        deliver();
    }

    private void terminate(Instance item, Kind reason) {
        active.remove(item.id);
        deadlines.remove(item);
        var owned = byOwner.get(item.owner);
        owned.remove(item);
        if (owned.isEmpty()) byOwner.remove(item.owner);
        notifyLater(item, reason, null);
    }

    private void notifyLater(Instance item, Kind kind, String verb) {
        notifications.addLast(new ObjectEvent(now, item.id, item.owner, item.spec.group(), kind, item.state, verb));
    }

    private void deliver() {
        if (delivering || notifications.isEmpty()) return;
        delivering = true;
        try {
            while (!notifications.isEmpty()) {
                var event = notifications.removeFirst();
                try {
                    listener.accept(event);
                } catch (RuntimeException failure) {
                    System.getLogger(ObjectEngine.class.getName()).log(System.Logger.Level.WARNING,
                            "Object listener failed for " + event.objectId(), failure);
                }
            }
        } finally {
            delivering = false;
        }
    }
}
