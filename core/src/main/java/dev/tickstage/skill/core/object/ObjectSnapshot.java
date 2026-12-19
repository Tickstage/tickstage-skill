package dev.tickstage.skill.core.object;

import java.util.Map;
import java.util.UUID;

/** Detached read model. The same objectId is never reused during an engine's lifetime. */
public record ObjectSnapshot(long objectId, UUID owner, String group, String state,
                             long createdTick, long expiresTick, Map<String, Double> values,
                             Map<String, Double> objectValues, dev.tickstage.skill.core.projectile.Vec3 position) {
    public ObjectSnapshot {
        values = Map.copyOf(values);
        objectValues = Map.copyOf(objectValues);
    }
}
