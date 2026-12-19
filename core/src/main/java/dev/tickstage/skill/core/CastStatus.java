package dev.tickstage.skill.core;

/** ENDED describes the timeline. Derived instances can outlive it. A time of -1 means not reached. */
public record CastStatus(CastHandle handle, Phase phase, CastResult result, int objects, int zones,
                         int projectiles, int effects, long releasedAt, long endedAt) {
    public enum Phase { PREPARING, RELEASED, ENDED, INTERRUPTED, CANCELLED, FAILED }
}
