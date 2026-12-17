package dev.tickstage.skill.paper.api;

import java.util.Set;
import java.util.UUID;

/**
 * Playback of imported effects for trusted plugins. Obtain with
 * {@code server.getServicesManager().load(TickstageFxApi.class)} on the primary server thread.
 * All calls require this thread. After disable, play returns CLOSED and queries throw
 * IllegalStateException. Acquire the replacement service after re-enable.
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

    /** Starts the named effect at the specified entity. All callers share playback limits. */
    Result play(UUID anchor, String effectId);

    /** Immutable snapshot of imported IDs. Existing snapshots survive catalog reloads. */
    Set<String> effectIds();

    /** Total running instances across skills and all API clients. */
    int activeInstances();
}
