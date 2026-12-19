package dev.tickstage.skill.paper.api;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;

public interface TickstageFxApi {
    enum Result {
        ACCEPTED,
        UNKNOWN_EFFECT,
        UNAVAILABLE,
        CLOSED
    }

    record Start(Result result, UUID instanceId) {
        public Start {
            Objects.requireNonNull(result);
            if ((result == Result.ACCEPTED) != (instanceId != null))
                throw new IllegalArgumentException("Only accepted playback has an instance ID");
        }
    }

    default Result play(UUID anchor, String effectId) {
        return start(anchor, effectId, false).result();
    }

    Start start(UUID anchor, String effectId, boolean hold);

    default Start startAt(UUID owner, String effectId, UUID world, double x, double y, double z,
                          float yaw, boolean hold) {
        return new Start(Result.UNAVAILABLE, null);
    }

    boolean active(UUID instanceId);

    boolean stop(UUID instanceId);

    Set<String> effectIds();

    int activeInstances();
}
