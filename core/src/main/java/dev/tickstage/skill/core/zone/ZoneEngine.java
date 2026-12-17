package dev.tickstage.skill.core.zone;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.CombatWorld;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.geometry.AreaTarget;
import dev.tickstage.skill.core.geometry.AreaAnchor;
import dev.tickstage.skill.core.geometry.GroundPoint;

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

/**
 * Single-threaded. One wake-up per zone, ordered by creation id when due together.
 * Callbacks may cancel, forget or close. Recursive create, tick and detonation are ignored.
 */
public final class ZoneEngine implements AutoCloseable {
    @FunctionalInterface
    public interface Listener {
        void effects(long id, UUID caster, UUID target, UUID center, String skillId, List<Action> effects);
    }

    private record Key(UUID caster, String name) {}

    private final CombatWorld world;
    private final Listener listener;
    private final Map<Long, Zone> active = new HashMap<>();
    private final Map<Key, Zone> named = new HashMap<>();
    private final TreeSet<Zone> schedule = new TreeSet<>(Comparator
            .comparingLong((Zone z) -> z.due).thenComparingLong(z -> z.id));
    private final Set<UUID> forgotten = new HashSet<>();
    private long now, lastId;
    private boolean dispatching, closed;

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

    public boolean friendly(UUID caster, String key) {
        var zone = named.get(new Key(caster, key));
        return zone != null && zone.spec.target() != AreaTarget.ENEMIES;
    }

    /** Silently cancel, or sample the current volume once for expiry effects only. */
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

    /** Returns zero if rejected or canceled while applying the first enter effects. */
    public long create(UUID caster, UUID primary, String skillId, ZoneSpec spec) {
        return create(caster, primary, skillId, spec, listener);
    }

    /** A released zone can retain an immutable snapshot of its source through this callback. */
    public long create(UUID caster, UUID primary, String skillId, ZoneSpec spec, Listener effects) {
        if (spec.anchor() == AreaAnchor.POINT) throw new IllegalArgumentException("Ground point required");
        return create(caster, spec.atCaster() ? caster : Objects.requireNonNull(primary), null, skillId, spec, effects);
    }

    /** The caster is the source actor for callbacks. Spatial queries always use the fixed point. */
    public long createAt(UUID caster, GroundPoint point, String skillId, ZoneSpec spec, Listener effects) {
        if (spec.anchor() != AreaAnchor.POINT) throw new IllegalArgumentException("Expected at: point");
        return create(caster, caster, Objects.requireNonNull(point), skillId, spec, effects);
    }

    private long create(UUID caster, UUID center, GroundPoint point, String skillId, ZoneSpec spec, Listener effects) {
        if (closed || dispatching) return 0;
        Skill.checkId(skillId);
        Zone zone = new Zone(++lastId, Objects.requireNonNull(caster), center, point, skillId, spec, Objects.requireNonNull(effects));
        active.put(zone.id, zone);
        // Route reentrant cancellation to the new zone, but retain its predecessor until creation succeeds.
        Zone previous = zone.key == null ? null : named.put(zone.key, zone);
        dispatching = true;
        try {
            advance(zone, false);
            if (!current(zone.id)) {
                if (previous != null && current(previous.id)) named.put(previous.key, previous);
                return 0;
            }
            if (previous != null) cancel(previous.id);
            return zone.id;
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
        return true;
    }

    private void unlink(Zone zone) {
        schedule.remove(zone);
        if (zone.key != null) named.remove(zone.key, zone);
    }

    /** Losing the caster or anchor ends a zone. Other actors leave silently on cleanup. */
    public void forget(UUID actor) {
        if (dispatching) forgotten.add(actor);
        active.values().removeIf(zone -> {
            if (zone.caster.equals(actor) || zone.center.equals(actor)) {
                unlink(zone);
                return true;
            }
            zone.members.remove(actor);
            return false;
        });
    }

    @Override
    public void close() {
        closed = true;
        schedule.clear();
        active.clear();
        named.clear();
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
                // Do not let a diagnostic callback stop other zones.
            }
        }
    }

    private final class Zone {
        final long id, started, expires;
        final UUID caster, center;
        final GroundPoint point;
        final String skillId;
        final Key key;
        final ZoneSpec spec;
        final Listener effects;
        final Set<UUID> members = new LinkedHashSet<>();
        long due;

        Zone(long id, UUID caster, UUID center, GroundPoint point, String skillId, ZoneSpec spec, Listener effects) {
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

        boolean anchored() {
            if (!current(id)) return false;
            if (!world.active(caster) || !current(id) || (!center.equals(caster) && !world.active(center))
                    || (point != null && !world.pointActive(caster, point)))
                cancel(id);
            return current(id);
        }

        void sample(boolean expireOnly) {
            if (!anchored()) return;
            var query = world.areas();
            if (!current(id)) return;
            // All allowed shapes are direction-independent. Do not retain a discarded primary.
            var candidates = point == null
                    ? spec.target().select(query, caster, center, center, spec.shape(), spec.limit(), spec.sight())
                    : query.atPoint(caster, point, spec.shape(), spec.limit(), spec.sight(), spec.target());
            if (!current(id)) return;
            var next = new LinkedHashSet<UUID>();
            for (UUID target : candidates) {
                if (!forgotten.contains(target) && (!caster.equals(target) || spec.target() == AreaTarget.PARTY)) next.add(target);
                if (next.size() == spec.limit()) break;
            }
            if (!expireOnly) updateMembers(next);
            if ((expireOnly || now == expires) && current(id))
                for (UUID target : next) if (!emit(target, spec.onExpire())) return;
        }

        void updateMembers(Set<UUID> next) {
            for (UUID target : List.copyOf(members)) {
                if (!next.contains(target)) {
                    members.remove(target);
                    if (!emit(target, spec.onExit())) return;
                }
            }
            for (UUID target : next) {
                if (!forgotten.contains(target) && members.add(target) && !emit(target, spec.onEnter())) return;
            }
            if (now > started && (now - started) % spec.intervalTicks() == 0)
                for (UUID target : next) if (!emit(target, spec.onPulse())) return;
        }

        boolean emit(UUID target, List<Action> actions) {
            if (actions.isEmpty() || forgotten.contains(target)) return current(id);
            if (!world.active(target) || forgotten.contains(target)
                    || (spec.target() != AreaTarget.ENEMIES && !spec.target().permits(world.areas(), caster, target))) {
                members.remove(target);
                return current(id);
            }
            if (!anchored() || forgotten.contains(target)) return current(id);
            effects.effects(id, caster, target, center, skillId, actions);
            // The last damage callback can kill the anchor without a synchronous forget.
            return anchored();
        }
    }
}
