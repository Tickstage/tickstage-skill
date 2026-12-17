package dev.tickstage.skill.core.motion;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** One motion per moving actor. A valid replacement starts on the next host tick. */
public final class MotionEngine implements AutoCloseable {
    private final MotionWorld world;
    private final Map<UUID, Track> tracks = new LinkedHashMap<>();
    private boolean ticking;
    private boolean starting;
    private boolean closed;
    private long cancellations;

    public MotionEngine(MotionWorld world) { this.world = Objects.requireNonNull(world); }

    public int size() { return tracks.size(); }

    public boolean start(UUID caster, UUID target, MotionSpec spec) {
        if (closed || starting || caster.equals(target)) return false;
        starting = true;
        try {
            long before = cancellations;
            var frame = world.frame(caster, target, spec.kind());
            if (closed || before != cancellations || frame.isEmpty()) return false;
            var plan = MotionPlan.create(spec, frame.get());
            if (plan.isEmpty()) return false;
            var mover = spec.kind() == MotionSpec.Kind.DASH ? caster : target;
            tracks.put(mover, new Track(caster, target, mover, frame.get().world(), plan.get()));
            return true;
        } catch (RuntimeException error) {
            report(caster, error);
            return false;
        } finally {
            starting = false;
        }
    }

    public boolean stop(UUID mover) {
        cancellations++;
        return tracks.remove(mover) != null;
    }

    public void forget(UUID actor) {
        cancellations++;
        tracks.values().removeIf(t -> t.caster.equals(actor) || t.target.equals(actor));
    }

    @Override public void close() {
        closed = true;
        tracks.clear();
    }

    public void tick() {
        if (closed || starting || ticking || tracks.isEmpty()) return;
        ticking = true;
        try {
            // A teleport callback can cancel, replace or close tracks, including the current one.
            for (var track : tracks.values().toArray(Track[]::new)) {
                if (tracks.get(track.mover) != track) continue;
                try {
                    if (!advance(track)) tracks.remove(track.mover, track);
                } catch (RuntimeException error) {
                    tracks.remove(track.mover, track);
                    report(track.caster, error);
                }
            }
        } finally {
            ticking = false;
        }
    }

    private boolean advance(Track track) {
        var plan = track.plan;
        var frame = world.frame(track.caster, track.target, plan.spec().kind());
        if (tracks.get(track.mover) != track || frame.isEmpty() || !frame.get().world().equals(track.world)) return false;
        double gap = plan.gap(frame.get());
        if (gap <= 0) return false;
        double distance = Math.min(gap, plan.step(++track.age));
        return world.move(track.mover, track.world, plan.heading().multiply(distance))
                && track.age < plan.spec().durationTicks() && distance < gap;
    }

    private void report(UUID caster, RuntimeException error) {
        try {
            world.onMotionError(caster, error);
        } catch (RuntimeException ignored) {
            // Diagnostics must not cancel unrelated actors.
        }
    }

    private static final class Track {
        final UUID caster, target, mover, world;
        final MotionPlan plan;
        int age;

        Track(UUID caster, UUID target, UUID mover, UUID world, MotionPlan plan) {
            this.caster = caster;
            this.target = target;
            this.mover = mover;
            this.world = world;
            this.plan = plan;
        }
    }
}
