package dev.tickstage.skill.core.zone;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.CombatWorld;
import dev.tickstage.skill.core.Skill;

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
 * Callbacks may cancel, forget or close. Recursive create and tick are ignored.
 */
public final class ZoneEngine implements AutoCloseable {
    @FunctionalInterface
    public interface Listener {
        void effects(long id, UUID caster, UUID target, UUID center, String skillId, List<Action> effects);
    }

    private final CombatWorld world;
    private final Listener listener;
    private final Map<Long, Zone> active = new HashMap<>();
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

    /** Returns zero if rejected or canceled while applying the first enter effects. */
    public long create(UUID caster, UUID primary, String skillId, ZoneSpec spec) {
        return create(caster, primary, skillId, spec, listener);
    }

    /** A released zone can retain an immutable snapshot of its source through this callback. */
    public long create(UUID caster, UUID primary, String skillId, ZoneSpec spec, Listener effects) {
        if (closed || dispatching) return 0;
        Skill.checkId(skillId);
        UUID center = spec.atCaster() ? caster : Objects.requireNonNull(primary);
        Zone zone = new Zone(++lastId, Objects.requireNonNull(caster), center, skillId, spec, Objects.requireNonNull(effects));
        active.put(zone.id, zone);
        dispatching = true;
        try {
            advance(zone);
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
            while (!schedule.isEmpty() && schedule.first().due == now) advance(schedule.removeFirst());
        } finally {
            forgotten.clear();
            dispatching = false;
        }
    }

    public boolean cancel(long id) {
        Zone zone = active.remove(id);
        if (zone == null) return false;
        schedule.remove(zone);
        return true;
    }

    /** Losing the caster or anchor ends a zone. Other actors leave silently on cleanup. */
    public void forget(UUID actor) {
        if (dispatching) forgotten.add(actor);
        active.values().removeIf(zone -> {
            if (zone.caster.equals(actor) || zone.center.equals(actor)) {
                schedule.remove(zone);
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
    }

    private void advance(Zone zone) {
        try {
            zone.sample();
            if (!current(zone.id)) return;
            if (now == zone.expires) {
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
        final String skillId;
        final ZoneSpec spec;
        final Listener effects;
        final Set<UUID> members = new LinkedHashSet<>();
        long due;

        Zone(long id, UUID caster, UUID center, String skillId, ZoneSpec spec, Listener effects) {
            this.effects = effects;
            this.id = id;
            this.caster = caster;
            this.center = center;
            this.skillId = skillId;
            this.spec = spec;
            this.started = now;
            this.expires = now + spec.durationTicks();
        }

        boolean anchored() {
            if (!current(id)) return false;
            if (!world.active(caster) || !current(id) || (!center.equals(caster) && !world.active(center)))
                cancel(id);
            return current(id);
        }

        void sample() {
            if (!anchored()) return;
            var query = world.areas();
            if (!current(id)) return;
            // All allowed shapes are direction-independent. Do not retain a discarded primary.
            var candidates = query.enemies(caster, center, center, spec.shape(), spec.limit(), spec.sight());
            if (!current(id)) return;
            var next = new LinkedHashSet<UUID>();
            for (UUID target : candidates) {
                if (!target.equals(caster) && !forgotten.contains(target)) next.add(target);
                if (next.size() == spec.limit()) break;
            }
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
            if (now == expires)
                for (UUID target : next) if (!emit(target, spec.onExpire())) return;
        }

        boolean emit(UUID target, List<Action> actions) {
            if (actions.isEmpty() || forgotten.contains(target)) return current(id);
            if (!world.active(target) || forgotten.contains(target)) {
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
