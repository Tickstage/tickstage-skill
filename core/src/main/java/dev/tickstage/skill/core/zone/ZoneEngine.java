package dev.tickstage.skill.core.zone;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.CombatWorld;
import dev.tickstage.skill.core.Condition;
import dev.tickstage.skill.core.geometry.AreaQuery;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.geometry.AreaTarget;
import dev.tickstage.skill.core.geometry.AreaAnchor;
import dev.tickstage.skill.core.geometry.GroundPoint;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

public final class ZoneEngine implements AutoCloseable {
    @FunctionalInterface
    public interface Listener {
        default boolean authorized() { return true; }
        default boolean matches(UUID caster, UUID target, Condition where) { return where == null; }
        default void member(long id, UUID caster, UUID target, UUID center, String skillId, List<Action> actions, int count) {
            effects(id, caster, target, center, skillId, actions);
        }
        default boolean permits(UUID target) { return true; }
        void effects(long id, UUID caster, UUID target, UUID center, String skillId, List<Action> effects);
    }

    private record Key(UUID caster, String name) {}

    private final CombatWorld world;
    private final Listener listener;
    private final Map<Long, Zone> active = new HashMap<>();
    private final Map<Key, Zone> named = new HashMap<>();
    private final Map<UUID, Set<Zone>> byActor = new HashMap<>();
    private final TreeSet<Zone> schedule = new TreeSet<>(Comparator
            .comparingLong((Zone z) -> z.due).thenComparingLong(z -> z.id));
    private final Set<UUID> forgotten = new HashSet<>();
    private long now, lastId;
    private boolean dispatching, closed, filtering;

    public ZoneEngine(CombatWorld world, Listener listener) {
        this.world = Objects.requireNonNull(world);
        this.listener = Objects.requireNonNull(listener);
    }

    public long currentTick() { return now; }
    public int size() { return active.size(); }
    public int pendingTasks() { return schedule.size(); }
    public boolean current(long id) { return active.containsKey(id); }

    public boolean has(UUID caster, String key) {
        var zone = named.get(new Key(caster, key));
        return zone != null && (zone.point == null || zone.anchored());
    }

    public boolean contains(UUID owner, UUID target, String skill) {
        var indexed = byActor.get(owner);
        if (indexed == null) return false;
        for (var zone : List.copyOf(indexed)) {
            if (!zone.caster.equals(owner) || !zone.skillId.equals(skill) || !zone.anchored()) continue;
            if (zone.spec.target() == AreaTarget.MOB_PLAYERS && !filtering) {
                var space = world.projectileWorld();
                if (space != null && zone.point != null) {
                    var position = space.position(target);
                    if (position.isEmpty() || !zone.spec.shape().contains(zone.point.position(), null, position.get())) continue;
                }
                if (zone.effects.permits(target) && zone.candidates().contains(target) && current(zone.id)) return true;
            } else if (zone.members.contains(target) && zone.effects.permits(target) && current(zone.id)) return true;
        }
        return false;
    }

    public boolean friendly(UUID caster, String key) {
        var zone = named.get(new Key(caster, key));
        return zone != null && !zone.spec.target().hostile();
    }

    public boolean end(UUID caster, String key, boolean expire) {
        if (closed || (expire && dispatching)) return false;
        var zone = named.get(new Key(caster, key));
        if (zone == null) return false;
        if (!expire) return cancel(zone.id);
        dispatching = true;
        try {
            schedule.remove(zone);
            advance(zone, true);
            return true;
        } finally {
            forgotten.clear();
            dispatching = false;
        }
    }

    public long create(UUID caster, UUID primary, String skillId, ZoneSpec spec) {
        return create(caster, primary, skillId, spec, listener);
    }

    public long create(UUID caster, UUID primary, String skillId, ZoneSpec spec, long castId) {
        return create(caster, primary, skillId, spec, listener, castId);
    }

    public long create(UUID caster, UUID primary, String skillId, ZoneSpec spec, Listener effects) {
        return create(caster, primary, skillId, spec, effects, 0);
    }

    public long create(UUID caster, UUID primary, String skillId, ZoneSpec spec, Listener effects, long castId) {
        if (spec.anchor() == AreaAnchor.POINT) throw new IllegalArgumentException("Ground point required");
        return create(caster, spec.atCaster() ? caster : Objects.requireNonNull(primary), null, skillId, spec, effects, castId);
    }

    public long createAt(UUID caster, GroundPoint point, String skillId, ZoneSpec spec, Listener effects) {
        return createAt(caster, point, skillId, spec, effects, 0);
    }

    public long createAt(UUID caster, GroundPoint point, String skillId, ZoneSpec spec, Listener effects, long castId) {
        if (spec.anchor() != AreaAnchor.POINT) throw new IllegalArgumentException("Expected at: point");
        return create(caster, caster, Objects.requireNonNull(point), skillId, spec, effects, castId);
    }

    private long create(UUID caster, UUID center, GroundPoint point, String skillId, ZoneSpec spec,
                        Listener effects, long castId) {
        if (castId < 0) throw new IllegalArgumentException("Negative cast ID");
        if (closed || dispatching) return 0;
        Skill.checkId(skillId);
        Zone zone = new Zone(++lastId, Objects.requireNonNull(caster), center, point, skillId, spec,
                Objects.requireNonNull(effects), castId);
        active.put(zone.id, zone);
        index(caster, zone);
        if (!caster.equals(center)) index(center, zone);
        Zone previous = zone.key == null ? null : named.put(zone.key, zone);
        dispatching = true;
        try {
            advance(zone, false);
            if (!current(zone.id)) {
                if (previous != null && current(previous.id)) named.put(previous.key, previous);
                return 0;
            }
            if (previous != null) cancel(previous.id);
            if (current(zone.id)) zone.startVisual();
            return current(zone.id) ? zone.id : 0;
        } finally {
            forgotten.clear();
            dispatching = false;
        }
    }

    public void tick() {
        if (closed || dispatching) return;
        now++;
        if (schedule.isEmpty() || schedule.first().due > now) return;
        dispatching = true;
        try {
            while (!schedule.isEmpty() && schedule.first().due == now) advance(schedule.removeFirst(), false);
        } finally {
            forgotten.clear();
            dispatching = false;
        }
    }

    public boolean cancel(long id) {
        Zone zone = active.remove(id);
        if (zone == null) return false;
        unlink(zone);
        zone.stopVisual();
        return true;
    }

    private void index(UUID actor, Zone zone) {
        byActor.computeIfAbsent(actor, ignored -> new LinkedHashSet<>()).add(zone);
    }

    private void unindex(UUID actor, Zone zone) {
        var zones = byActor.get(actor);
        if (zones != null && zones.remove(zone) && zones.isEmpty()) byActor.remove(actor);
    }

    private void unlink(Zone zone) {
        unindex(zone.caster, zone);
        if (!zone.caster.equals(zone.center)) unindex(zone.center, zone);
        for (UUID member : zone.members) if (!zone.anchor(member)) unindex(member, zone);
        schedule.remove(zone);
        if (zone.key != null) named.remove(zone.key, zone);
    }

    public int countCast(UUID owner, long castId) {
        var affected = byActor.get(owner);
        if (castId <= 0 || affected == null) return 0;
        int count = 0;
        for (var zone : affected) if (zone.caster.equals(owner) && zone.castId == castId) count++;
        return count;
    }

    public int clearCast(UUID owner, long castId) {
        return castId <= 0 ? 0 : clear(owner, castId);
    }

    public int clearOwned(UUID owner) { return clear(owner, 0); }

    private int clear(UUID owner, long castId) {
        var affected = byActor.get(owner);
        if (affected == null) return 0;
        var selected = new ArrayList<Zone>();
        for (var zone : affected)
            if (zone.caster.equals(owner) && (castId == 0 || zone.castId == castId)) selected.add(zone);
        return clearBatch(selected);
    }

    public int clearSkills(Set<String> ids) {
        return clearBatch(active.values().stream().filter(zone -> ids.contains(zone.skillId)).toList());
    }

    private int clearBatch(List<Zone> selected) {
        for (var zone : selected) {
            active.remove(zone.id);
            unlink(zone);
        }
        for (var zone : selected) zone.stopVisual();
        return selected.size();
    }

    public void forget(UUID actor) {
        if (dispatching) forgotten.add(actor);
        var affected = byActor.remove(actor);
        if (affected == null) return;
        List<Zone> stopped = null;
        for (var zone : affected) {
            if (zone.anchor(actor)) {
                active.remove(zone.id);
                unlink(zone);
                if (zone.visual != null || zone.boundary != null) {
                    if (stopped == null) stopped = new ArrayList<>();
                    stopped.add(zone);
                }
            } else zone.members.remove(actor);
        }
        if (stopped != null) stopped.forEach(Zone::stopVisual);
    }

    @Override
    public void close() {
        closed = true;
        schedule.clear();
        var remaining = List.copyOf(active.values());
        active.clear();
        named.clear();
        byActor.clear();
        remaining.forEach(Zone::stopVisual);
    }

    private void advance(Zone zone, boolean expireOnly) {
        try {
            zone.sample(expireOnly);
            if (!current(zone.id)) return;
            if (expireOnly || now == zone.expires) {
                cancel(zone.id);
                return;
            }
            zone.due = Math.min(now + zone.spec.intervalTicks(), zone.expires);
            schedule.add(zone);
        } catch (RuntimeException error) {
            cancel(zone.id);
            try {
                world.onError(zone.caster, zone.skillId, error);
            } catch (RuntimeException ignored) {
            }
        }
    }

    private final class Zone {
        final long id, started, expires, castId;
        final UUID caster, center;
        final GroundPoint point;
        final String skillId;
        final Key key;
        final ZoneSpec spec;
        final Listener effects;
        final Set<UUID> members = new LinkedHashSet<>();
        long due;
        UUID visual;
        CombatWorld.AreaVisual boundary;

        Zone(long id, UUID caster, UUID center, GroundPoint point, String skillId, ZoneSpec spec,
             Listener effects, long castId) {
            this.castId = castId;
            this.effects = effects;
            this.id = id;
            this.caster = caster;
            this.center = center;
            this.point = point;
            this.skillId = skillId;
            this.spec = spec;
            this.key = spec.key() == null ? null : new Key(caster, spec.key());
            this.started = now;
            this.expires = now + spec.durationTicks();
        }

        void startVisual() {
            try {
                boundary = world.boundary(caster, center, point, spec);
                refreshBoundary();
            } catch (RuntimeException error) {
                visualError(error);
            }
            if (!current(id)) { stopVisual(); return; }
            var fx = spec.fx();
            if (fx == null || fx.id().equals(Action.Fx.BOUNDARY)) return;
            try {
                visual = world.startZoneFx(fx, caster, center, point);
                if (!current(id)) stopVisual();
            } catch (RuntimeException error) {
                visualError(error);
            }
        }

        void refreshBoundary() {
            if (boundary == null) return;
            try { boundary.refresh(); }
            catch (RuntimeException error) { visualError(error); }
        }

        void stopVisual() {
            if (boundary != null) {
                var open = boundary;
                boundary = null;
                try { open.close(); }
                catch (RuntimeException error) { visualError(error); }
            }
            if (visual == null) return;
            var instance = visual;
            visual = null;
            try {
                world.stopZoneFx(instance);
            } catch (RuntimeException error) {
                visualError(error);
            }
        }

        void visualError(RuntimeException error) {
            try {
                world.onError(caster, skillId, error);
            } catch (RuntimeException ignored) {
            }
        }

        boolean anchored() {
            if (!current(id)) return false;
            if (!effects.authorized() || !world.active(caster) || !current(id) || (!center.equals(caster) && !world.active(center))
                    || (point != null && !world.pointActive(caster, point)))
                cancel(id);
            return current(id);
        }

        List<UUID> candidates() {
            return candidates(spec.shape(), spec.limit(), spec.sight(), spec.selection());
        }

        List<UUID> candidates(dev.tickstage.skill.core.geometry.AreaShape shape, int limit, boolean sight, AreaQuery.Selection selection) {
            if (!current(id)) return List.of();
            boolean previous = filtering;
            filtering = true;
            try {
                return world.areas().select(new AreaQuery.Search(caster, center, center, null, point, shape, limit,
                        sight, spec.target(), selection.sort(), target -> effects.permits(target) && current(id)
                        && effects.matches(caster, target, selection.where())));
            } finally {
                filtering = previous;
            }
        }

        void sample(boolean expireOnly) {
            if (!anchored()) return;
            var candidates = candidates();
            if (!current(id)) return;
            var next = new LinkedHashSet<UUID>();
            for (UUID target : candidates) {
                if (effects.permits(target) && !forgotten.contains(target) && (!caster.equals(target) || spec.target() == AreaTarget.PARTY)) next.add(target);
                if (next.size() == spec.limit()) break;
            }
            if (!expireOnly) updateMembers(next);
            if (!expireOnly && now > started && now < expires && current(id)) refreshBoundary();
            if ((expireOnly || now == expires) && current(id)) {
                if (spec.onResolve() != null && anchored()) resolve(next);
                for (UUID target : next) if (!emit(target, spec.onExpire())) return;
            }
        }

        void resolve(Set<UUID> next) {
            var resolution = spec.onResolve();
            next.removeIf(target -> forgotten.contains(target) || !effects.permits(target) || !world.active(target)
                    || !spec.target().permits(world.areas(), caster, target));
            if (!anchored()) return;
            if (next.size() >= resolution.min()) {
                for (UUID target : next) {
                    if (!anchored()) return;
                    if (!forgotten.contains(target) && effects.permits(target) && world.active(target) && current(id))
                        effects.member(id, caster, target, center, skillId, resolution.members(), next.size());
                }
                return;
            }
            var fallback = resolution.otherwise();
            if (fallback == null) return;
            var candidates = candidates(fallback.shape(), fallback.limit(), fallback.sight(), fallback.selection());
            for (UUID target : candidates) if (!emit(target, fallback.effects())) return;
        }

        boolean anchor(UUID actor) { return caster.equals(actor) || center.equals(actor); }

        void removeMember(UUID target) {
            if (members.remove(target) && !anchor(target)) unindex(target, this);
        }

        void updateMembers(Set<UUID> next) {
            for (UUID target : List.copyOf(members)) {
                if (!next.contains(target)) {
                    removeMember(target);
                    if (!emit(target, spec.onExit())) return;
                }
            }
            for (UUID target : next) {
                if (forgotten.contains(target) || !members.add(target)) continue;
                if (!anchor(target)) index(target, this);
                if (!emit(target, spec.onEnter())) return;
            }
            if (now > started && (now - started) % spec.intervalTicks() == 0)
                for (UUID target : next) if (!emit(target, spec.onPulse())) return;
        }

        boolean emit(UUID target, List<Action> actions) {
            if (actions.isEmpty() || forgotten.contains(target)) return current(id);
            if (!effects.permits(target) || !world.active(target) || forgotten.contains(target)
                    || (spec.target() != AreaTarget.ENEMIES && !spec.target().permits(world.areas(), caster, target))) {
                removeMember(target);
                return current(id);
            }
            if (!anchored() || forgotten.contains(target)) return current(id);
            effects.effects(id, caster, target, center, skillId, actions);
            return anchored();
        }
    }
}
