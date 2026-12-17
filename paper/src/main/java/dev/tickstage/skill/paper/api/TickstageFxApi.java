package dev.tickstage.skill.paper.api;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Playback of imported effects for trusted plugins. Obtain with
 * {@code server.getServicesManager().load(TickstageFxApi.class)} on the primary server thread.
 * All calls require this thread. After disable, playback requests report CLOSED.
 * Queries and stop throw IllegalStateException. Acquire a fresh service after re-enable.
 */
public interface TickstageFxApi {
    enum Result {
        /** Playback started, including effects that finish on their first tick. */
        ACCEPTED,
        /** The current import catalog has no effect with this ID. */
        UNKNOWN_EFFECT,
        /** The anchor is unavailable, the shared budget is full, or the player rejected playback. */
        UNAVAILABLE,
        /** The plugin has disabled this service. */
        CLOSED
    }

    /** Only an accepted start returns an instance ID. Keep it private to the owning plugin. */
    record Start(Result result, UUID instanceId) {
        public Start {
            Objects.requireNonNull(result);
            if ((result == Result.ACCEPTED) != (instanceId != null))
                throw new IllegalArgumentException("Only accepted playback has an instance ID");
        }
    }

    /** Starts a normal one-shot playback. All callers share playback limits. */
    default Result play(UUID anchor, String effectId) {
        return start(anchor, effectId, false).result();
    }

    /**
     * Start at the given entity. With hold enabled, keep the final state until stopped,
     * the anchor becomes unavailable or the file's timeout is reached. An accepted
     * one-shot can already be complete when this method returns.
     */
    Start start(UUID anchor, String effectId, boolean hold);

    /**
     * Start at a fixed world position. Yaw is in Minecraft degrees and applies when the file follows yaw.
     * The owner shares its normal playback limits and must remain valid in that world.
     * The point's chunk must stay loaded. Older implementations may report UNAVAILABLE.
     */
    default Start startAt(UUID owner, String effectId, UUID world, double x, double y, double z,
                          float yaw, boolean hold) {
        return new Start(Result.UNAVAILABLE, null);
    }

    /** True while this instance is playing or holding. Null and unknown IDs return false. */
    boolean active(UUID instanceId);

    /** Request a stop for this instance alone. Returns false if inactive or already stopping. */
    boolean stop(UUID instanceId);

    /** Immutable snapshot of imported IDs. Existing snapshots survive catalog reloads. */
    Set<String> effectIds();

    /** Total running instances across skills and all API clients. */
    int activeInstances();
}
