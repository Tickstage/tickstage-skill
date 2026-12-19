package dev.tickstage.skill.core.object;

import java.util.UUID;

/** State after the transition. Only explicit commands populate verb. HIT denotes contact, not confirmed damage. */
public record ObjectEvent(long tick, long objectId, UUID owner, String group, Kind kind, String state, String verb,
                          long castId) {
    public ObjectEvent(long tick, long objectId, UUID owner, String group, Kind kind, String state, String verb) {
        this(tick, objectId, owner, group, kind, state, verb, 0);
    }

    public enum Kind { SPAWNED, STATE_CHANGED, HIT, DAMAGED, BLOCKED, ARRIVED, EXPIRED, DISSOLVED }
}
