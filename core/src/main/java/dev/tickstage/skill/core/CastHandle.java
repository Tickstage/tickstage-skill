package dev.tickstage.skill.core;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/** Opaque identity. Retaining it does not retain a caster, world, catalog or cast program. */
public final class CastHandle {
    private static final AtomicLong IDS = new AtomicLong();
    private final long id = IDS.incrementAndGet();
    private final UUID owner;
    private final String skillId;
    private final Object engine;
    CastStatus.Phase phase = CastStatus.Phase.PREPARING;
    CastResult result = CastResult.ACCEPTED;
    long releasedAt = -1, endedAt = -1;
    private final long startedAt;

    CastHandle(Object engine, UUID owner, String skillId, long now) {
        this.engine = engine;
        this.owner = owner;
        this.skillId = skillId;
        startedAt = now;
    }
    public long id() { return id; }
    public UUID owner() { return owner; }
    public String skillId() { return skillId; }
    public long startedAt() { return startedAt; }
    boolean belongsTo(Object key) { return engine == key; }
}
