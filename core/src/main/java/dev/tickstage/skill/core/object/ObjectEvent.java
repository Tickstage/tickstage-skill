package dev.tickstage.skill.core.object;

import java.util.UUID;

/** State after the transition. Only STATE_CHANGED carries a verb. */
public record ObjectEvent(long tick, long objectId, UUID owner, String group, Kind kind, String state, String verb) {
    public enum Kind { SPAWNED, STATE_CHANGED, HIT, BLOCKED, ARRIVED, EXPIRED, DISSOLVED }
}
