package dev.tickstage.skill.core;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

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
    private final int windupTicks;
    public int windupTicks() { return windupTicks; }

    CastHandle(Object engine, UUID owner, String skillId, long now) {
        this(engine, owner, skillId, now, 0);
    }
    CastHandle(Object engine, UUID owner, String skillId, long now, int windupTicks) {
        this.windupTicks = windupTicks;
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
