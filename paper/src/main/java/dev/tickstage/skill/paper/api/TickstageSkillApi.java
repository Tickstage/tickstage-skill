package dev.tickstage.skill.paper.api;

import dev.tickstage.skill.core.CastHandle;
import dev.tickstage.skill.core.object.ObjectEvent;
import dev.tickstage.skill.core.CastStatus;
import dev.tickstage.skill.core.geometry.GroundPoint;
import dev.tickstage.skill.core.DamageRequest;
import dev.tickstage.skill.core.DamageResult;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Server-side service for trusted plugins. Obtain with
 * {@code server.getServicesManager().load(TickstageSkillApi.class)}.
 * Depend on TickstageSkill and use its API at runtime without shading a second copy.
 * Authorize player requests in the calling plugin. Casts still use the shared engine's
 * targeting, cost, cooldown and damage rules.
 *
 * <p>All operations require the primary server thread. Off-thread calls throw
 * {@link IllegalStateException}. After disable, casts return {@link Result#CLOSED}
 * and other operations throw {@link IllegalStateException}. Acquire a fresh service
 * when TickstageSkill is re-enabled.
 */
public interface TickstageSkillApi {
    enum Result {
        ACCEPTED, UNKNOWN_SKILL, BUSY, CONTROLLED, CAPACITY, NO_OBJECT, NO_ZONE, NOT_CHARGING, TOO_EARLY, RECOVERING, COOLDOWN, INSUFFICIENT_RESOURCE, RESOURCE_ERROR, VARIABLE_ERROR, RESOURCE_UNAVAILABLE, PARTY_UNAVAILABLE, COMBAT_UNAVAILABLE, EXTENSION_UNAVAILABLE,
        INVALID_CASTER, INVALID_TARGET, CLOSED, NOT_AUTHORIZED
    }

    /**
     * Cast at level 1. Use a null target for self-targeted, aimed or ground-point skills. ACCEPTED may begin a windup
     * and does not guarantee a hit. Never retry an uncertain resource transaction.
     */
    default Result cast(UUID caster, UUID target, String skillId) {
        return cast(caster, target, skillId, 1);
    }

    /**
     * Cast at the level authorized by the calling plugin. For aimed shots pass null. The server reads the caster’s current eye pose on each firing tick.
     * CLOSED and UNKNOWN_SKILL take precedence over level validation.
     * @throws IllegalArgumentException if level is outside 1 through {@link #maxLevel(String)}
     */
    Result cast(UUID caster, UUID target, String skillId, int level);

    /**
     * Check the caller's authorization on admission and at each preparation boundary up to payment.
     * The non-null permit must be synchronous, read-only and non-blocking on the server thread.
     * False or a runtime exception denies activation without payment or cooldown. A previously
     * accepted windup can therefore end without release. Released effects never recheck the permit.
     */
    Result cast(UUID caster, UUID target, String skillId, int level, BooleanSupplier permit);

    /**
     * Supply a ground surface for a point skill, for example from a boss controller.
     * The caster need not face the point. Same-world, loaded terrain, reach, line of sight
     * and the upper collision surface are checked both at admission and before payment.
     * Null, inaccessible points and non-point skills return INVALID_TARGET.
     */
    Result castAt(UUID caster, GroundPoint point, String skillId, int level);

    /** Explicit point with the same authorization checks as the guarded cast overload. */
    Result castAt(UUID caster, GroundPoint point, String skillId, int level, BooleanSupplier permit);

    default Result castAt(UUID caster, GroundPoint point, String skillId) {
        return castAt(caster, point, skillId, 1);
    }

    /** The exact handle returned by the engine for this admission. Rejected calls never reuse a prior handle. */
    record TrackedCast(Result result, CastHandle handle) {
        public TrackedCast {
            java.util.Objects.requireNonNull(result);
            if ((result == Result.ACCEPTED) != (handle != null))
                throw new IllegalArgumentException("Only accepted casts have handles");
        }
    }

    /** As cast, including the same authorization checks and metrics. Store the returned handle, not its ID. */
    TrackedCast castTracked(UUID caster, UUID target, String skillId, int level, BooleanSupplier permit);

    default TrackedCast castTracked(UUID caster, UUID target, String skillId, int level) {
        return castTracked(caster, target, skillId, level, () -> true);
    }

    /** As castAt, tracking the locked ground point independently of later casts by this actor. */
    TrackedCast castAtTracked(UUID caster, GroundPoint point, String skillId, int level, BooleanSupplier permit);

    default TrackedCast castAtTracked(UUID caster, GroundPoint point, String skillId, int level) {
        return castAtTracked(caster, point, skillId, level, () -> true);
    }

    /** Snapshot or null for a foreign handle. An ended timeline may still own independent instances. */
    CastStatus status(CastHandle handle);

    interface Subscription extends AutoCloseable {
        /** Idempotent. Unsubscribe before disabling your plugin. */
        @Override void close();
    }

    /** Observe subsequent timeline transitions for all casters. No replay. */
    default Subscription subscribeCasts(Consumer<CastStatus> listener) {
        return subscribeCasts(null, listener);
    }

    /** Observe one caster, or all casters when owner is null. Primary thread only.
     * Successful admission emits PREPARING, even for instant casts. RELEASED follows
     * payment and precedes actions. Terminal events are ENDED, CANCELLED, INTERRUPTED
     * or FAILED. FAILED with ACCEPTED means an execution error after release; otherwise
     * result gives the rejection reason at the preparation boundary. Initial rejections
     * emit nothing. ENDED finishes the timeline only: poll status(handle) for surviving
     * derived instances. Events may arrive before castTracked returns. Listeners must
     * be read-only; defer commands to a subsequent tick. Service close drops listeners. */
    Subscription subscribeCasts(UUID owner, Consumer<CastStatus> listener);

    /** Observe future object transitions for all owners. No replay. */
    default Subscription subscribeObjects(Consumer<ObjectEvent> listener) {
        return subscribeObjects(null, listener);
    }

    /** Observe one owner, or all owners when null. Includes managed and API casts, with
     * the original spawning cast ID even when a later command caused the transition.
     * HIT reports contact. DAMAGED indicates gameplay confirmed health loss. The position
     * is a snapshot, absent for objects without motion. No visual is required.
     * Synchronous, read-only, primary thread. Defer commands and unsubscribe on disable. */
    Subscription subscribeObjects(UUID owner, Consumer<ObjectEvent> listener);

    /** Observe future skill damage attempts for all casters. No replay. */
    default Subscription subscribeDamage(Consumer<DamageEntry> listener) {
        return subscribeDamage(null, listener);
    }

    /** Filter by request.caster (null selects all), including untracked casts and delayed
     * effects. IDs of zero mean no known source cast or object. Reports completed pipeline
     * attempts, including immunity and cancellation, not arbitrary Bukkit damage events.
     * A diagnostic UNKNOWN is possible even after contact or a health change when attribution
     * is ambiguous. This stream neither enables history retention nor modifies gameplay.
     * Synchronous, read-only, primary thread. Defer commands and unsubscribe on disable. */
    Subscription subscribeDamage(UUID owner, Consumer<DamageEntry> listener);

    /** A completed damage attempt, not a contact. A zero submission never reached the backend.
     * UNKNOWN carries NaN health loss. Absorption changes and possible invulnerability frames
     * are observations, not proven causes. Detail is display text, not a stable machine code. */
    record DamageEntry(DamageRequest request, double submitted, DamageResult result,
                       boolean absorptionChanged, boolean possibleFrames, String detail) {}

    /** Oldest first. Total includes entries displaced from the 64-entry window.
     * When expired, neither total nor entries is available; zero does not imply no damage. */
    record DamageHistory(long total, boolean expired, List<DamageEntry> entries) {
        public DamageHistory { entries = List.copyOf(entries); }
        public boolean truncated() { return total > entries.size(); }
    }

    /** Immutable snapshot for castTracked/castAtTracked, including later derived damage.
     * Returns null for a foreign handle. Retains the 512 most recently admitted or updated
     * tracked casts, each for 1200 ticks since admission or last settlement. Eviction is final.
     * Reading, clearing a cast or changing the command watch does not reset this history. */
    DamageHistory damageHistory(CastHandle handle);

    /** Stop this cast and its surviving objects, zones, projectiles and managed effects.
     * Returns false if idle, foreign or in a combat callback. No refund or cooldown reset. */
    boolean clearCast(CastHandle handle);

    /** Encounter reset. Returns the number of active casts and independent instances actually stopped.
     * Returns zero on nested dispatch. Schedule the reset outside combat callbacks. */
    int clearOwned(UUID owner);

    /** Current skill level limit (1 to 1000). Unknown skill IDs throw IllegalArgumentException. */
    int maxLevel(String skillId);

    default Result cast(UUID caster, String skillId) {
        return cast(caster, null, skillId);
    }

    /** Manually release an active charge. TOO_EARLY keeps charging. */
    Result release(UUID caster);

    /** Returns elapsed charge ticks, or -1 if the actor is not charging. */
    long chargeTicks(UUID caster);

    /** True if an interruptible cast was stopped. */
    boolean interrupt(UUID caster);

    /**
     * Force-stop the active cast, including uninterruptible preparation or pending timeline steps.
     * Returns false if idle. No refund or cooldown reset. Independent effects already spawned persist.
     */
    boolean cancel(UUID caster);

    /** Named zones are scoped to their caster and survive a catalog reload until ended. */
    boolean hasZone(UUID actor, String key);

    /** End only this caster's zone. When expire is true, apply its expiry actions to current members.
     * Returns false if missing or if requested recursively during combat processing. */
    boolean endZone(UUID actor, String key, boolean expire);

    /** Remaining server ticks. Unknown skill IDs throw IllegalArgumentException. */
    long cooldownRemaining(UUID caster, String skillId);

    /** Current balance, including regeneration. Unknown resource IDs throw IllegalArgumentException. */
    double balance(UUID actor, String resourceId);

    /** Active stacks contributed by this source to this target, or zero if absent. */
    int stacks(UUID source, UUID target, String statusId);

    /** Immutable snapshot of the current registry. A reload does not mutate earlier snapshots. */
    Set<String> skillIds();
}
