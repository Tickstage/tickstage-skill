package dev.tickstage.skill.core.object;

import dev.tickstage.skill.core.projectile.Vec3;
import java.util.UUID;

/** State after the transition. Only explicit commands populate verb. HIT denotes contact, not confirmed damage. */
public record ObjectEvent(long tick, long objectId, UUID owner, String group, Kind kind, String state, String verb,
                          long castId, Vec3 position) {
    /** Position snapshots the swept point at dispatch, or null for stationary objects.
     * BLOCKED records first terrain contact even though the object stays on the safe side. */
    public ObjectEvent(long tick, long objectId, UUID owner, String group, Kind kind, String state, String verb,
                       long castId) {
        this(tick, objectId, owner, group, kind, state, verb, castId, null);
    }

    public ObjectEvent(long tick, long objectId, UUID owner, String group, Kind kind, String state, String verb) {
        this(tick, objectId, owner, group, kind, state, verb, 0);
    }

    public enum Kind { SPAWNED, STATE_CHANGED, HIT, DAMAGED, BLOCKED, ARRIVED, EXPIRED, DISSOLVED }
}
