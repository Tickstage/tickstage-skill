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
import java.util.function.Predicate;
import java.util.function.Consumer;

public interface TickstageSkillApi {
    enum Result {
        ACCEPTED, UNKNOWN_SKILL, BUSY, CONTROLLED, CAPACITY, NO_OBJECT, NO_ZONE, NOT_CHARGING, TOO_EARLY, RECOVERING, COOLDOWN, INSUFFICIENT_RESOURCE, RESOURCE_ERROR, VARIABLE_ERROR, RESOURCE_UNAVAILABLE, PARTY_UNAVAILABLE, COMBAT_UNAVAILABLE, EXTENSION_UNAVAILABLE, MODEL_UNAVAILABLE,
        INVALID_CASTER, INVALID_TARGET, CLOSED, NOT_AUTHORIZED
    }

    default Result cast(UUID caster, UUID target, String skillId) {
        return cast(caster, target, skillId, 1);
    }

    default Result cast(UUID caster, UUID target, String skillId, int level) {
        return cast(caster, target, skillId, level, () -> true);
    }

    Result cast(UUID caster, UUID target, String skillId, int level, BooleanSupplier permit);

    default Result castAt(UUID caster, GroundPoint point, String skillId, int level) {
        return castAt(caster, point, skillId, level, () -> true);
    }

    Result castAt(UUID caster, GroundPoint point, String skillId, int level, BooleanSupplier permit);

    default Result castAt(UUID caster, GroundPoint point, String skillId) {
        return castAt(caster, point, skillId, 1);
    }

    Result trigger(UUID caster, UUID target, String skillId, int level, BooleanSupplier permit, Predicate<UUID> recipientPermit);

    Result triggerAt(UUID caster, GroundPoint point, String skillId, int level, BooleanSupplier permit, Predicate<UUID> recipientPermit);

    record TrackedCast(Result result, CastHandle handle) {
        public TrackedCast {
            java.util.Objects.requireNonNull(result);
            if ((result == Result.ACCEPTED) != (handle != null))
                throw new IllegalArgumentException("Only accepted casts have handles");
        }
    }

    default TrackedCast castTracked(UUID caster, UUID target, String skillId, int level, BooleanSupplier permit) {
        return castTracked(caster, target, skillId, level, permit, ignored -> true);
    }

    TrackedCast castTracked(UUID caster, UUID target, String skillId, int level, BooleanSupplier permit,
                              Predicate<UUID> recipientPermit);

    default TrackedCast castTracked(UUID caster, UUID target, String skillId, int level) {
        return castTracked(caster, target, skillId, level, () -> true);
    }

    default TrackedCast castAtTracked(UUID caster, GroundPoint point, String skillId, int level, BooleanSupplier permit) {
        return castAtTracked(caster, point, skillId, level, permit, ignored -> true);
    }

    TrackedCast castAtTracked(UUID caster, GroundPoint point, String skillId, int level, BooleanSupplier permit,
                              Predicate<UUID> recipientPermit);

    default TrackedCast castAtTracked(UUID caster, GroundPoint point, String skillId, int level) {
        return castAtTracked(caster, point, skillId, level, () -> true);
    }

    CastStatus status(CastHandle handle);

    interface Subscription extends AutoCloseable {
        @Override void close();
    }

    default Subscription subscribeCasts(Consumer<CastStatus> listener) {
        return subscribeCasts(null, listener);
    }

    Subscription subscribeCasts(UUID owner, Consumer<CastStatus> listener);

    default Subscription subscribeObjects(Consumer<ObjectEvent> listener) {
        return subscribeObjects(null, listener);
    }

    Subscription subscribeObjects(UUID owner, Consumer<ObjectEvent> listener);

    default Subscription subscribeDamage(Consumer<DamageEntry> listener) {
        return subscribeDamage(null, listener);
    }

    Subscription subscribeDamage(UUID owner, Consumer<DamageEntry> listener);

    record DamageEntry(DamageRequest request, double submitted, DamageResult result,
                       boolean absorptionChanged, boolean possibleFrames, String detail) {}

    record DamageHistory(long total, boolean expired, List<DamageEntry> entries) {
        public DamageHistory { entries = List.copyOf(entries); }
        public boolean truncated() { return total > entries.size(); }
    }

    DamageHistory damageHistory(CastHandle handle);

    boolean interruptCast(CastHandle handle);

    boolean clearCast(CastHandle handle);

    int clearOwned(UUID owner);

    default int resetEncounter(UUID owner) { return clearOwned(owner); }

    long revision(String skillId);

    String targetType(String skillId);

    double range(String skillId, int level);

    int maxLevel(String skillId);

    default Result cast(UUID caster, String skillId) {
        return cast(caster, null, skillId);
    }

    Result release(UUID caster);

    long chargeTicks(UUID caster);

    boolean interrupt(UUID caster);

    boolean cancel(UUID caster);

    boolean hasZone(UUID actor, String key);

    boolean endZone(UUID actor, String key, boolean expire);

    long cooldownRemaining(UUID caster, String skillId);

    double balance(UUID actor, String resourceId);

    int stacks(UUID source, UUID target, String statusId);

    Set<String> skillIds();
}
