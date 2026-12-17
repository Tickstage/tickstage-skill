package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.CastResult;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.SkillEngine;
import dev.tickstage.skill.core.geometry.GroundPoint;

import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** Main-thread timing of synchronous engine entry points. A manual release is a separate attempt. */
final class CastMetrics {
    private final SkillEngine engine;
    private final TickSamples samples;
    private long attempts;
    private long accepted;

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
            return count(permit == null ? engine.cast(actor, target, skill, level)
                    : engine.castChecked(actor, target, skill, level, permit));
        } finally {
            record(start);
        }
    }

    CastResult castAt(UUID actor, GroundPoint point, Skill skill, int level) {
        long start = System.nanoTime();
        try {
            return count(engine.castAt(actor, point, skill, level));
        } finally {
            record(start);
        }
    }

    CastResult release(UUID actor) {
        long start = System.nanoTime();
        try {
            return count(engine.release(actor));
        } finally {
            record(start);
        }
    }

    private CastResult count(CastResult result) {
        if (result == CastResult.ACCEPTED) accepted++;
        return result;
    }

    private void record(long start) {
        samples.record(System.nanoTime() - start);
        attempts++;
    }

    TickSamples.Snapshot snapshot() { return samples.snapshot(); }
    long attempts() { return attempts; }
    long accepted() { return accepted; }
}
