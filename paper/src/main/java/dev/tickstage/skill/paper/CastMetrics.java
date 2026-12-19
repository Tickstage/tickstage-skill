package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.CastResult;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.SkillEngine;
import dev.tickstage.skill.core.geometry.GroundPoint;

import java.util.Objects;
import java.util.StringJoiner;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** Main-thread timing of synchronous engine entry points. A manual release is a separate attempt. */
final class CastMetrics {
    private final SkillEngine engine;
    private final TickSamples samples;
    private final Outcomes casts = new Outcomes();
    private final Outcomes releases = new Outcomes();

    // Fixed-size counters only. Format details on demand, never on the cast path.
    private static final class Outcomes {
        private final long[] counts = new long[CastResult.values().length];
        private long attempts;

        CastResult count(CastResult result) {
            counts[result.ordinal()]++;
            return result;
        }

        long accepted() { return counts[CastResult.ACCEPTED.ordinal()]; }

        String describe(String label) {
            var reasons = new StringJoiner("  ");
            long returned = 0;
            for (var result : CastResult.values()) {
                long n = counts[result.ordinal()];
                returned += n;
                if (n > 0 && result != CastResult.ACCEPTED) reasons.add(result.name() + "=" + n);
            }
            if (attempts > returned) reasons.add("异常=" + (attempts - returned));
            return label + "受理 " + accepted() + " / " + attempts
                    + (reasons.length() == 0 ? "" : "  未受理 " + reasons);
        }
    }

    CastMetrics(SkillEngine engine, int capacity) {
        this.engine = Objects.requireNonNull(engine);
        samples = new TickSamples(capacity);
    }

    void checkEngine(SkillEngine expected) {
        if (engine != expected) throw new IllegalArgumentException("Metrics belong to a different skill engine");
    }

    CastResult cast(UUID actor, UUID target, Skill skill, int level) {
        return cast(actor, target, skill, level, null);
    }

    CastResult cast(UUID actor, UUID target, Skill skill, int level, BooleanSupplier permit) {
        long start = System.nanoTime();
        try {
            return casts.count(permit == null ? engine.cast(actor, target, skill, level)
                    : engine.castChecked(actor, target, skill, level, permit));
        } finally {
            record(start, casts);
        }
    }

    CastResult castAt(UUID actor, GroundPoint point, Skill skill, int level) {
        return castAt(actor, point, skill, level, null);
    }

    CastResult castAt(UUID actor, GroundPoint point, Skill skill, int level, BooleanSupplier permit) {
        long start = System.nanoTime();
        try {
            return casts.count(permit == null ? engine.castAt(actor, point, skill, level)
                    : engine.castAtChecked(actor, point, skill, level, permit));
        } finally {
            record(start, casts);
        }
    }

    CastResult release(UUID actor) {
        long start = System.nanoTime();
        try {
            return releases.count(engine.release(actor));
        } finally {
            record(start, releases);
        }
    }

    private void record(long start, Outcomes outcomes) {
        samples.record(System.nanoTime() - start);
        outcomes.attempts++;
    }

    TickSamples.Snapshot snapshot() { return samples.snapshot(); }
    long attempts() { return casts.attempts + releases.attempts; }
    long accepted() { return casts.accepted() + releases.accepted(); }
    String castSummary() { return casts.describe("施法"); }
    String releaseSummary() { return releases.describe("手动释放"); }
}
