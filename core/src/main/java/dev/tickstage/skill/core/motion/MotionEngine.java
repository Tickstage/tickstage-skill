package dev.tickstage.skill.core.motion;

import dev.tickstage.skill.core.projectile.Vec3;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.Set;
import java.util.function.Predicate;

public final class MotionEngine implements AutoCloseable {
    private final MotionWorld world;
    private final Map<UUID, Track> tracks = new LinkedHashMap<>();
    private final Map<UUID, Track> byCounterpart = new HashMap<>();
    private boolean ticking;
    private boolean starting;
    private boolean closed;
    private long cancellations;

    public MotionEngine(MotionWorld world) { this.world = Objects.requireNonNull(world); }

    public int size() { return tracks.size(); }

    public boolean canDash(UUID actor, Vec3 direction) {
        return MotionPlan.dashHeading(direction) != null && dashWorld(actor) != null;
    }

    public boolean startDash(UUID actor, Vec3 direction, MotionSpec spec) {
        return startDash(actor, direction, spec, null);
    }

    public boolean startDash(UUID actor, Vec3 direction, MotionSpec spec, String skill) {
        return startDash(actor, direction, spec, skill, 0);
    }

    public boolean startDash(UUID actor, Vec3 direction, MotionSpec spec, String skill, long castId) {
        if (spec == null || spec.kind() != MotionSpec.Kind.DASH) return false;
        var heading = MotionPlan.dashHeading(direction);
        if (heading == null) return false;
        UUID origin = dashWorld(actor);
        if (origin == null) return false;
        var plan = new MotionPlan(spec, heading, spec.distance());
        replace(new Track(actor, null, actor, origin, plan, skill, castId, null));
        return true;
    }

    private UUID dashWorld(UUID actor) {
        if (closed || starting || actor == null) return null;
        starting = true;
        try {
            long before = cancellations;
            var origin = world.dashWorld(actor);
            return closed || before != cancellations ? null : origin.orElse(null);
        } catch (RuntimeException error) {
            report(actor, error);
            return null;
        } finally {
            starting = false;
        }
    }

    public boolean start(UUID caster, UUID target, MotionSpec spec) {
        return start(caster, target, spec, null);
    }

    public boolean start(UUID caster, UUID target, MotionSpec spec, String skill) {
        return start(caster, target, spec, skill, 0);
    }

    public boolean start(UUID caster, UUID target, MotionSpec spec, String skill, long castId) {
        return start(caster, target, spec, skill, castId, null);
    }

    public boolean start(UUID caster, UUID target, MotionSpec spec, String skill, long castId,
                         Predicate<UUID> playerPermit) {
        if (closed || starting || target == null || caster.equals(target)) return false;
        if (playerPermit != null && spec.kind() == MotionSpec.Kind.DASH) return false;
        starting = true;
        try {
            long before = cancellations;
            var frame = playerPermit == null ? world.frame(caster, target, spec.kind())
                    : world.mobPlayerFrame(caster, target);
            if (closed || before != cancellations || frame.isEmpty()) return false;
            var plan = MotionPlan.create(spec, frame.get());
            if (plan.isEmpty()) return false;
            var mover = spec.kind() == MotionSpec.Kind.DASH ? caster : target;
            replace(new Track(caster, target, mover, frame.get().world(), plan.get(), skill, castId, playerPermit));
            return true;
        } catch (RuntimeException error) {
            report(caster, error);
            return false;
        } finally {
            starting = false;
        }
    }

    private void replace(Track track) {
        var previous = tracks.put(track.mover, track);
        if (previous != null) unindex(previous);
        UUID other = track.counterpart();
        if (other == null) return;
        track.next = byCounterpart.put(other, track);
        if (track.next != null) track.next.previous = track;
    }

    private void unindex(Track track) {
        UUID other = track.counterpart();
        if (other == null) return;
        if (track.previous != null) track.previous.next = track.next;
        else if (track.next == null) byCounterpart.remove(other);
        else byCounterpart.put(other, track.next);
        if (track.next != null) track.next.previous = track.previous;
        track.previous = track.next = null;
    }

    private void finish(Track track) {
        if (tracks.remove(track.mover, track)) unindex(track);
    }

    public boolean stop(UUID mover) {
        cancellations++;
        var track = tracks.remove(mover);
        if (track == null) return false;
        unindex(track);
        return true;
    }

    public int countCast(UUID source, long castId) {
        var self = tracks.get(source);
        int count = self != null && self.caster.equals(source) && self.castId == castId ? 1 : 0;
        for (var t = byCounterpart.get(source); t != null; t = t.next)
            if (t.caster.equals(source) && t.castId == castId) count++;
        return count;
    }

    public int clearSource(UUID source, long castId) {
        var selected = tracks.values().stream().filter(t -> t.caster.equals(source)
                && (castId == 0 || t.castId == castId)).toList();
        selected.forEach(this::finish);
        return selected.size();
    }

    public int clearSkills(Set<String> ids) {
        var selected = tracks.values().stream().filter(t -> t.skill != null && ids.contains(t.skill)).toList();
        selected.forEach(this::finish);
        return selected.size();
    }

    public void forget(UUID actor) {
        stop(actor);
        for (Track track = byCounterpart.remove(actor); track != null; track = track.next)
            tracks.remove(track.mover, track);
    }

    @Override public void close() {
        closed = true;
        tracks.clear();
        byCounterpart.clear();
    }

    public void tick() {
        if (closed || starting || ticking || tracks.isEmpty()) return;
        ticking = true;
        try {
            for (var track : tracks.values().toArray(Track[]::new)) {
                if (tracks.get(track.mover) != track) continue;
                try {
                    if (!advance(track)) finish(track);
                } catch (RuntimeException error) {
                    finish(track);
                    report(track.caster, error);
                }
            }
        } finally {
            ticking = false;
        }
    }

    private boolean advance(Track track) {
        var plan = track.plan;
        double gap = Double.POSITIVE_INFINITY;
        if (track.target == null) {
            if (!track.world.equals(world.dashWorld(track.caster).orElse(null))) return false;
        } else {
            if (track.playerPermit != null) {
                try {
                    if (!track.playerPermit.test(track.target) || tracks.get(track.mover) != track) return false;
                } catch (RuntimeException | LinkageError denied) {
                    return false;
                }
            }
            var frame = track.playerPermit == null ? world.frame(track.caster, track.target, plan.spec().kind())
                    : world.mobPlayerFrame(track.caster, track.target);
            if (frame.isEmpty() || !frame.get().world().equals(track.world)) return false;
            gap = plan.gap(frame.get());
        }
        if (tracks.get(track.mover) != track || gap <= 0) return false;
        double distance = Math.min(gap, plan.step(++track.age));
        return world.move(track.mover, track.world, plan.heading().multiply(distance))
                && track.age < plan.spec().durationTicks() && distance < gap;
    }

    private void report(UUID caster, RuntimeException error) {
        try {
            world.onMotionError(caster, error);
        } catch (RuntimeException ignored) {
        }
    }

    private static final class Track {
        final UUID caster, target, mover, world;
        final MotionPlan plan;
        final String skill;
        final long castId;
        final Predicate<UUID> playerPermit;
        int age;
        Track previous, next;

        UUID counterpart() { return mover.equals(caster) ? target : caster; }

        Track(UUID caster, UUID target, UUID mover, UUID world, MotionPlan plan, String skill, long castId,
              Predicate<UUID> playerPermit) {
            this.playerPermit = playerPermit;
            this.castId = castId;
            this.skill = skill;
            this.caster = caster;
            this.target = target;
            this.mover = mover;
            this.world = world;
            this.plan = plan;
        }
    }
}
