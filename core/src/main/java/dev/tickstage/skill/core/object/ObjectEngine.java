package dev.tickstage.skill.core.object;

import dev.tickstage.skill.core.variable.Variables;
import dev.tickstage.skill.core.CombatWorld;
import dev.tickstage.skill.core.projectile.Vec3;
import dev.tickstage.skill.core.projectile.ProjectileWorld;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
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
        final long id, created, expires, castId;
        final UUID owner;
        final ObjectSpec spec;
        final String skill;
        final Variables frame;
        String state;
        Flight flight;
        int level;

        Instance(long id, UUID owner, ObjectSpec spec, long now, Variables frame, long castId, String skill) {
            this.skill = skill;
            this.castId = castId;
            this.id = id;
            this.owner = owner;
            this.spec = spec;
            this.created = now;
            this.expires = now + spec.lifetimeTicks();
            this.frame = frame;
            this.state = spec.initial();
        }

        String transition(String group, String verb, UUID target) {
            if (!spec.group().equals(group)) return null;
            String next = spec.verbs().get(verb);
            if (flight != null && "seek".equals(next) && (target == null || owner.equals(target))) return null;
            if (flight != null && flight.guarding) {
                // Recalling during the automatic return still has to disarm the next acquisition.
                // Likewise, a manual attack overrides the automatic target even during pursuit.
                if ("guard".equals(next)) return null;
                if ("return".equals(next) || "seek".equals(next)) return next;
            }
            return state.equals(next) ? null : next;
        }
    }

    @FunctionalInterface
    public interface Impact {
        boolean hit(UUID owner, UUID target, String skill, double amount, long objectId,
                    ObjectSpec program, Variables variables, int level);
    }

    private final Map<Long, Instance> moving = new LinkedHashMap<>();
    private final int maxObjects, maxPerOwner, maxMoving;
    private final Consumer<ObjectEvent> listener;
    private final Map<Long, Instance> active = new LinkedHashMap<>();
    private final Map<UUID, LinkedHashSet<Instance>> byOwner = new HashMap<>();
    private final TreeSet<Instance> deadlines = new TreeSet<>(Comparator
            .comparingLong((Instance i) -> i.expires).thenComparingLong(i -> i.id));
    private final ArrayDeque<ObjectEvent> notifications = new ArrayDeque<>();
    private long now, lastId;
    private boolean delivering, closed;

    public ObjectEngine(int maxObjects, int maxPerOwner, Consumer<ObjectEvent> listener) {
        this(maxObjects, maxPerOwner, maxObjects, listener);
    }

    public ObjectEngine(int maxObjects, int maxPerOwner, int maxMoving, Consumer<ObjectEvent> listener) {
        if (maxObjects < 0 || maxPerOwner < 0 || maxMoving < 0) throw new IllegalArgumentException("Negative object capacity");
        this.maxMoving = maxMoving;
        this.maxObjects = maxObjects;
        this.maxPerOwner = maxPerOwner;
        this.listener = Objects.requireNonNull(listener);
    }

    public long currentTick() { return now; }
    public int size() { return active.size(); }

    /** Detached, creation-ordered positions for presentation. Never exposes an object's mutable frame. */
    public record Pose(long id, UUID owner, Vec3 position, String group, Vec3 forward, double tip, String state) {
        public Pose(long id, UUID owner, Vec3 position, String group, Vec3 forward, double tip) {
            this(id, owner, position, group, forward, tip, "orbit");
        }
        public Pose(long id, UUID owner, Vec3 position, String group, Vec3 forward) {
            this(id, owner, position, group, forward, 0);
        }
        public Pose(long id, UUID owner, Vec3 position) {
            this(id, owner, position, "", new Vec3(0, 0, 1));
        }
    }

    public List<Pose> poses(int limit) {
        if (limit < 0) throw new IllegalArgumentException("Negative pose limit");
        if (limit == 0 || moving.isEmpty()) return List.of();
        var poses = new ArrayList<Pose>(Math.min(limit, moving.size()));
        for (var item : moving.values()) {
            poses.add(new Pose(item.id, item.owner, item.flight.path.position(), item.spec.group(), item.flight.forward(),
                    item.spec.motion().tip(), item.flight.displayState(item.state, now)));
            if (poses.size() == limit) break;
        }
        return List.copyOf(poses);
    }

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
                        item.frame.castSnapshot(), item.frame.objectSnapshot(),
                        item.flight == null ? null : item.flight.path.position(), item.castId));
        }
        return List.copyOf(result);
    }

    public boolean canSpawn(UUID owner, int count) {
        return !closed && !delivering && owner != null && count > 0 && count <= maxObjects - size()
                && count <= maxPerOwner - size(owner) && count <= Long.MAX_VALUE - lastId;
    }

    public boolean canSpawn(UUID owner, int count, ObjectSpec spec) {
        return canSpawn(owner, count) && (spec.motion() == null || count <= maxMoving - moving.size());
    }

    public boolean spawn(UUID owner, ObjectSpec spec, int count) {
        return spawn(owner, spec, count, new Variables());
    }

    /** All or nothing. Values are immutable snapshots, never references to a mutable cast context. */
    public boolean spawn(UUID owner, ObjectSpec spec, int count, Map<String, Double> values) {
        if (!canSpawn(owner, count, spec)) return false;
        return spawn(owner, spec, count, Variables.forObject(new Variables.Owner(), values));
    }

    /** Cast variables are captured by value. Object variables start empty on each new instance. */
    public boolean spawn(UUID owner, ObjectSpec spec, int count, Variables variables) {
        return spawn(owner, spec, count, variables, null, null);
    }

    public boolean spawn(UUID owner, ObjectSpec spec, int count, Variables variables, String skill, Vec3 center) {
        return spawn(owner, spec, count, variables, skill, center, null);
    }

    public boolean spawn(UUID owner, ObjectSpec spec, int count, Variables variables,
                         String skill, Vec3 center, ProjectileWorld space) {
        return spawn(owner, spec, count, variables, skill, center, space, 0);
    }

    public boolean spawn(UUID owner, ObjectSpec spec, int count, Variables variables,
                         String skill, Vec3 center, ProjectileWorld space, long castId) {
        return spawn(owner, spec, count, variables, skill, center, space, castId, 1);
    }

    public boolean spawn(UUID owner, ObjectSpec spec, int count, Variables variables,
                         String skill, Vec3 center, ProjectileWorld space, long castId, int level) {
        if (level < 1 || level > 1000) throw new IllegalArgumentException("Invalid object level");
        if (castId < 0) throw new IllegalArgumentException("Negative cast ID");
        if (!canSpawn(owner, count, spec)) return false;
        if (spec.motion() != null && (center == null || skill == null)) return false;
        Objects.requireNonNull(spec);
        Objects.requireNonNull(variables);
        // Resolve terrain before publishing any instance. One failed query cannot leave half a group.
        Flight[] paths = null;
        if (spec.motion() != null) {
            paths = new Flight[count];
            Vec3 forward = space == null ? new Vec3(0, 0, 1) : facing(space, owner);
            for (int i = 0; i < count; i++) {
                paths[i] = new Flight(spec.motion(), i, count, center, now, "guard".equals(spec.initial()));
                if (space != null) paths[i].place(space, owner, center, forward);
            }
            if (!canSpawn(owner, count, spec)) return false;
        }
        var owned = byOwner.computeIfAbsent(owner, ignored -> new LinkedHashSet<>());
        for (int i = 0; i < count; i++) {
            var item = new Instance(++lastId, owner, spec, now, variables.forObject(), castId, skill);
            item.level = level;
            if (paths != null) {
                item.flight = paths[i];
                moving.put(item.id, item);
            }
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
        return canCommand(owner, group, verb, null);
    }

    public boolean canCommand(UUID owner, String group, String verb, UUID target) {
        var owned = byOwner.get(owner);
        if (closed || delivering || owned == null) return false;
        for (var item : owned) if (item.transition(group, verb, target) != null) return true;
        return false;
    }

    /** A mixed group can contain different ranges after reload. Reject partial launches. */
    public double seekRange(UUID owner, String group, String verb, UUID target) {
        double result = Double.POSITIVE_INFINITY;
        var owned = byOwner.get(owner);
        if (owned != null) for (var item : owned) {
            if (item.flight != null && "seek".equals(item.transition(group, verb, target)))
                result = Math.min(result, item.flight.spec.range());
        }
        return result;
    }

    /** Returns the number of actual changes. Missing verbs and repeating the current state are no-ops. */
    public int command(UUID owner, String group, String verb) {
        return command(owner, group, verb, null);
    }

    public int command(UUID owner, String group, String verb, UUID target) {
        var owned = byOwner.get(owner);
        if (closed || delivering || owned == null) return 0;
        int changed = 0;
        // Retained objects may have different policies or ranges after a catalog reload.
        record Policy(double range, int limit) {}
        Map<Policy, TargetOrder> orders = null;
        for (var item : owned) {
            String next = item.transition(group, verb, target);
            if (next == null) continue;
            if (item.flight != null) {
                item.flight.guarding = "guard".equals(next);
                item.flight.enter(now, "seek".equals(next) ? target : null, item.state);
                if ("seek".equals(next) && item.spec.maxTargets() > 1) {
                    if (orders == null) orders = new HashMap<>();
                    var key = new Policy(item.flight.spec.range(), item.spec.maxTargets());
                    item.flight.order = orders.computeIfAbsent(key, k -> new TargetOrder(target, k.limit()));
                }
            }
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

    private static Vec3 facing(ProjectileWorld space, UUID owner) {
        return space.aim(owner).map(a -> a.direction()).orElse(new Vec3(0, 0, 1));
    }

    /** Snapshot the work list because damage callbacks can detach an owner or close the engine. */
    public void move(CombatWorld world, Impact impact) {
        if (closed || delivering || moving.isEmpty()) return;
        var queries = new FlightQueries();
        var headings = new HashMap<UUID, Vec3>();
        for (var item : List.copyOf(moving.values())) {
            if (!active.containsKey(item.id)) continue;
            var flight = item.flight;
            try {
                var center = world.projectileWorld().position(item.owner).orElse(null);
                if (center == null || !world.active(item.owner)) {
                    queries.invalidate();
                    dissolve(item.owner, item.id);
                    continue;
                }
                var outcome = flight.advance(world, queries, item.owner, center, item.state, now - item.created, now,
                        headings.computeIfAbsent(item.owner, owner -> facing(world.projectileWorld(), owner)),
                        item.spec.retarget());
                if (!active.containsKey(item.id)) continue;
                if (outcome != Flight.Outcome.MOVED) queries.invalidate();
                switch (outcome) {
                    case MOVED -> {
                        // Scan once per second at 20 TPS. Global IDs spread even single-object groups
                        // across ticks; the selected flight starts on the next tick, never twice now.
                        if (item.state.equals("guard") && now % 20 == item.id % 20) {
                            queries.invalidate();
                            var enemy = TargetOrder.guard(world, item.owner, flight.spec.range(),
                                    flight.slot, item.spec.maxTargets());
                            if (enemy != null && active.containsKey(item.id) && item.state.equals("guard")) {
                                flight.enter(now, enemy, item.state);
                                item.state = "seek";
                                notifyLater(item, Kind.STATE_CHANGED, null);
                                deliver();
                            }
                        }
                        continue;
                    }
                    case STUCK -> { dissolve(item.owner, item.id); continue; }
                    case ARRIVED -> {
                        item.state = flight.guarding ? "guard" : "orbit";
                        notifyLater(item, Kind.ARRIVED, null);
                    }
                    case HIT, BLOCKED, LOST -> {
                        item.state = "return";
                        if (outcome == Flight.Outcome.HIT) notifyLater(item, Kind.HIT, null);
                        if (outcome == Flight.Outcome.BLOCKED) notifyLater(item, Kind.BLOCKED, null);
                    }
                }
                flight.enter(now, null, null);
                notifyLater(item, Kind.STATE_CHANGED, null);
                deliver();
                if (outcome == Flight.Outcome.HIT && active.containsKey(item.id) && flight.spec.damage() > 0
                        && impact.hit(item.owner, flight.victim, item.skill, flight.spec.damage(), item.id,
                                item.spec, item.frame, item.level) && active.containsKey(item.id)) {
                    notifyLater(item, Kind.DAMAGED, null);
                    deliver();
                }
            } catch (RuntimeException error) {
                queries.invalidate();
                dissolve(item.owner, item.id);
                world.projectileWorld().onProjectileError(item.owner, item.id, error);
            }
        }
    }

    public boolean current(long id) { return active.containsKey(id); }

    public boolean dissolve(UUID owner, long objectId) {
        var item = active.get(objectId);
        if (item == null || !item.owner.equals(owner)) return false;
        terminate(item, Kind.DISSOLVED);
        deliver();
        return true;
    }

    /** Zero means untracked or no longer live. Terminal events retain their original cast ID. */
    public long castOf(long objectId) {
        var item = active.get(objectId);
        return item == null ? 0 : item.castId;
    }

    public int countCast(UUID owner, long castId) {
        var owned = byOwner.get(owner);
        if (castId <= 0 || owned == null) return 0;
        int count = 0;
        for (var item : owned) if (item.castId == castId) count++;
        return count;
    }

    public int clearCast(UUID owner, long castId) {
        if (castId <= 0) return 0;
        var owned = byOwner.get(owner);
        if (owned == null) return 0;
        int count = 0;
        for (var item : List.copyOf(owned)) {
            if (item.castId != castId) continue;
            terminate(item, Kind.DISSOLVED);
            count++;
        }
        deliver();
        return count;
    }

    public int clearSkills(Set<String> ids) {
        var selected = active.values().stream().filter(i -> i.skill != null && ids.contains(i.skill)).toList();
        for (var item : selected) terminate(item, Kind.DISSOLVED);
        deliver();
        return selected.size();
    }

    public int clearOwned(UUID owner) {
        var owned = byOwner.get(owner);
        if (owned == null) return 0;
        int count = owned.size();
        while (!owned.isEmpty()) terminate(owned.getFirst(), Kind.DISSOLVED);
        deliver();
        return count;
    }

    public void detach(UUID owner) { clearOwned(owner); }

    @Override public void close() {
        if (closed) return;
        closed = true;
        for (var item : active.values()) notifyLater(item, Kind.DISSOLVED, null);
        active.clear();
        moving.clear();
        byOwner.clear();
        deadlines.clear();
        deliver();
    }

    private void terminate(Instance item, Kind reason) {
        active.remove(item.id);
        moving.remove(item.id);
        deadlines.remove(item);
        var owned = byOwner.get(item.owner);
        owned.remove(item);
        if (owned.isEmpty()) byOwner.remove(item.owner);
        notifyLater(item, reason, null);
    }

    private void notifyLater(Instance item, Kind kind, String verb) {
        var flight = item.flight;
        Vec3 position = flight == null ? null : kind == Kind.BLOCKED ? flight.blockedAt : flight.path.position();
        notifications.addLast(new ObjectEvent(now, item.id, item.owner, item.spec.group(), kind, item.state, verb,
                item.castId, position));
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
