package dev.tickstage.skill.core;

public record CastStatus(CastHandle handle, Phase phase, CastResult result, int objects, int zones,
                         int projectiles, int effects, long releasedAt, long endedAt, int residuals) {
    public enum Phase { PREPARING, RELEASED, ENDED, INTERRUPTED, CANCELLED, FAILED }
}
