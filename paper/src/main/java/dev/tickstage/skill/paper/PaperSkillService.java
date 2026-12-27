package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.SkillEngine;
import dev.tickstage.skill.paper.api.TickstageSkillApi;
import dev.tickstage.skill.core.CastHandle;
import dev.tickstage.skill.core.object.ObjectEvent;
import dev.tickstage.skill.core.CastStatus;
import dev.tickstage.skill.core.geometry.GroundPoint;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.Consumer;

final class PaperSkillService implements TickstageSkillApi {
    private static final java.util.concurrent.atomic.AtomicLong GENERATION = new java.util.concurrent.atomic.AtomicLong();
    private final Map<String, Long> revisions = new java.util.HashMap<>();
    private final BooleanSupplier primaryThread;
    private SkillEngine engine;
    private CastMetrics metrics;
    private final CastDamageLedger ledger;
    private final CombatEvents events;
    private final Set<Subscription> subscriptions = new HashSet<>();
    private Supplier<Map<String, Skill>> catalog;
    private java.util.function.BiPredicate<UUID,Skill> authorized = (id, skill) -> true;

    void authorize(java.util.function.BiPredicate<UUID,Skill> check) { authorized = check; }

    private BooleanSupplier guard(UUID caster, Skill skill, BooleanSupplier permit) {
        return () -> permit.getAsBoolean() && authorized.test(caster, skill);
    }

    PaperSkillService(SkillEngine engine, Supplier<Map<String, Skill>> catalog, BooleanSupplier primaryThread) {
        this(engine, catalog, primaryThread, new CastMetrics(engine, 1));
    }

    PaperSkillService(SkillEngine engine, Supplier<Map<String, Skill>> catalog, BooleanSupplier primaryThread,
                      CastMetrics metrics) {
        this(engine, catalog, primaryThread, metrics, new DamageWatch());
    }

    PaperSkillService(SkillEngine engine, Supplier<Map<String, Skill>> catalog, BooleanSupplier primaryThread,
                      CastMetrics metrics, DamageWatch watch) {
        ledger = watch.ledger;
        events = watch.events;
        metrics.checkEngine(engine);
        this.metrics = metrics;
        this.engine = Objects.requireNonNull(engine);
        this.catalog = Objects.requireNonNull(catalog);
        this.primaryThread = Objects.requireNonNull(primaryThread);
        published(Set.of());
    }

    void published(Set<String> retired) {
        var current = catalog.get().keySet();
        revisions.keySet().retainAll(current);
        long revision = GENERATION.incrementAndGet();
        for (String id : current) {
            if (retired.contains(id) || !revisions.containsKey(id)) revisions.put(id, revision);
        }
    }

    @Override public long revision(String skillId) {
        checkThread();
        return engine == null || skillId == null ? 0 : revisions.getOrDefault(skillId, 0L);
    }

    private void checkThread() {
        if (!primaryThread.getAsBoolean()) throw new IllegalStateException("Skill API requires the primary server thread");
    }

    private void checkOpen() {
        checkThread();
        if (engine == null) throw new IllegalStateException("Skill service closed");
    }

    @Override
    public Result cast(UUID caster, UUID target, String skillId, int level, BooleanSupplier permit) {
        return cast(caster, target, skillId, level, permit, ignored -> true);
    }

    private Result cast(UUID caster, UUID target, String skillId, int level, BooleanSupplier permit,
                        Predicate<UUID> recipientPermit) {
        Objects.requireNonNull(permit);
        checkThread();
        if (engine == null) return Result.CLOSED;
        if (events.delivering()) return Result.BUSY;
        Skill skill = skillId == null ? null : catalog.get().get(skillId);
        if (skill == null) return Result.UNKNOWN_SKILL;
        return translate(metrics.cast(caster, target, skill, level, guard(caster, skill, permit), recipientPermit));
    }

    @Override
    public Result castAt(UUID caster, GroundPoint point, String skillId, int level, BooleanSupplier permit) {
        return castAt(caster, point, skillId, level, permit, ignored -> true);
    }

    private Result castAt(UUID caster, GroundPoint point, String skillId, int level, BooleanSupplier permit,
                        Predicate<UUID> recipientPermit) {
        Objects.requireNonNull(permit);
        checkThread();
        if (engine == null) return Result.CLOSED;
        if (events.delivering()) return Result.BUSY;
        Skill skill = skillId == null ? null : catalog.get().get(skillId);
        if (skill == null) return Result.UNKNOWN_SKILL;
        return translate(metrics.castAt(caster, point, skill, level, guard(caster, skill, permit), recipientPermit));
    }

    @Override public Result trigger(UUID caster, UUID target, String skillId, int level, BooleanSupplier permit,
                                    Predicate<UUID> recipientPermit) {
        return triggerInternal(caster, target, null, skillId, level, permit, recipientPermit);
    }

    @Override public Result triggerAt(UUID caster, GroundPoint point, String skillId, int level, BooleanSupplier permit,
                                      Predicate<UUID> recipientPermit) {
        if (point == null) return Result.INVALID_TARGET;
        return triggerInternal(caster, null, point, skillId, level, permit, recipientPermit);
    }

    private Result triggerInternal(UUID caster, UUID target, GroundPoint point, String id, int level,
                                   BooleanSupplier permit, Predicate<UUID> recipients) {
        checkThread();
        if (engine == null) return Result.CLOSED;
        if (events.delivering()) return Result.BUSY;
        var skill = id == null ? null : catalog.get().get(id);
        if (skill == null) return Result.UNKNOWN_SKILL;
        return translate(engine.trigger(caster, target, point, skill, level, guard(caster, skill, permit), recipients));
    }

    @Override
    public TrackedCast castTracked(UUID caster, UUID target, String skillId, int level, BooleanSupplier permit,
                                   Predicate<UUID> recipientPermit) {
        Objects.requireNonNull(recipientPermit);
        checkThread();
        var current = engine;
        if (current == null) return new TrackedCast(Result.CLOSED, null);
        return ledger.track(() -> current.lastCast(caster),
                () -> tracked(current, caster, cast(caster, target, skillId, level, permit, recipientPermit)));
    }

    @Override
    public TrackedCast castAtTracked(UUID caster, GroundPoint point, String skillId, int level, BooleanSupplier permit,
                                   Predicate<UUID> recipientPermit) {
        Objects.requireNonNull(recipientPermit);
        checkThread();
        var current = engine;
        if (current == null) return new TrackedCast(Result.CLOSED, null);
        return ledger.track(() -> current.lastCast(caster),
                () -> tracked(current, caster, castAt(caster, point, skillId, level, permit, recipientPermit)));
    }

    private static TrackedCast tracked(SkillEngine current, UUID caster, Result result) {
        return new TrackedCast(result, result == Result.ACCEPTED ? current.lastCast(caster) : null);
    }

    @Override public CastStatus status(CastHandle handle) {
        checkOpen();
        return engine.status(Objects.requireNonNull(handle));
    }

    @Override public Subscription subscribeCasts(UUID owner, Consumer<CastStatus> listener) {
        checkOpen();
        return register(engine.observeCasts(owner, listener));
    }

    @Override public Subscription subscribeObjects(UUID owner, Consumer<ObjectEvent> listener) {
        checkOpen();
        return register(events.objects.subscribe(owner, listener));
    }

    @Override public Subscription subscribeDamage(UUID owner, Consumer<DamageEntry> listener) {
        checkOpen();
        return register(events.damage.subscribe(owner, listener));
    }

    private Subscription register(Runnable unsubscribe) {
        var token = new Registration(this, unsubscribe);
        subscriptions.add(token);
        return token;
    }

    private static final class Registration implements Subscription {
        private PaperSkillService service;
        private Runnable unsubscribe;

        Registration(PaperSkillService service, Runnable unsubscribe) {
            this.service = service;
            this.unsubscribe = unsubscribe;
        }

        @Override public void close() {
            if (service == null) return;
            service.checkThread();
            service.subscriptions.remove(this);
            unsubscribe.run();
            unsubscribe = null;
            service = null;
        }
    }

    @Override public DamageHistory damageHistory(CastHandle handle) {
        return status(handle) == null ? null : ledger.snapshot(handle.id());
    }

    @Override public boolean interruptCast(CastHandle handle) {
        checkThread();
        return engine != null && !events.delivering() && engine.interruptCast(handle);
    }

    @Override public boolean clearCast(CastHandle handle) {
        checkOpen();
        return !events.delivering() && engine.clearCast(Objects.requireNonNull(handle));
    }

    @Override public int resetEncounter(UUID owner) {
        checkOpen();
        return events.delivering() ? 0 : engine.resetEncounter(Objects.requireNonNull(owner));
    }

    @Override public int clearOwned(UUID owner) {
        checkOpen();
        return events.delivering() ? 0 : engine.clearOwned(Objects.requireNonNull(owner));
    }

    @Override
    public String targetType(String skillId) {
        checkOpen();
        var skill = skillId == null ? null : catalog.get().get(skillId);
        return skill == null ? "" : skill.target() == Skill.Target.MOB_PLAYER ? "enemy" : skill.target().name().toLowerCase(java.util.Locale.ROOT);
    }

    @Override
    public double range(String skillId, int level) {
        checkOpen();
        var skill = skillId == null ? null : catalog.get().get(skillId);
        return skill == null || level < 1 || level > skill.maxLevel() ? -1 : skill.range();
    }

    @Override
    public int maxLevel(String skillId) {
        return requireSkill(skillId).maxLevel();
    }

    @Override
    public Result release(UUID caster) {
        checkThread();
        if (engine == null) return Result.CLOSED;
        if (events.delivering()) return Result.BUSY;
        var result = translate(metrics.release(caster));
        String id = engine.activeSkillId(caster);
        Skill active = id == null ? null : catalog.get().get(id);
        if (result == Result.TOO_EARLY || result == Result.NOT_CHARGING && active != null && active.charge() != null
                && engine.preparing(caster,active.id())) engine.cancel(caster);
        return result;
    }

    @Override
    public long chargeTicks(UUID caster) {
        checkOpen();
        return engine.chargeTicks(caster);
    }

    private Result translate(dev.tickstage.skill.core.CastResult result) {
        return switch (result) {
            case VARIABLE_ERROR -> Result.VARIABLE_ERROR;
            case NO_OBJECT -> Result.NO_OBJECT;
            case NO_ZONE -> Result.NO_ZONE;
            case NOT_CHARGING -> Result.NOT_CHARGING;
            case TOO_EARLY -> Result.TOO_EARLY;
            case RECOVERING -> Result.RECOVERING;
            case ACCEPTED -> Result.ACCEPTED;
            case PARTY_UNAVAILABLE -> Result.PARTY_UNAVAILABLE;
            case MODEL_UNAVAILABLE -> Result.MODEL_UNAVAILABLE;
            case EXTENSION_UNAVAILABLE -> Result.EXTENSION_UNAVAILABLE;
            case COMBAT_UNAVAILABLE -> Result.COMBAT_UNAVAILABLE;
            case CONTROLLED -> Result.CONTROLLED;
            case CAPACITY -> Result.CAPACITY;
            case BUSY -> Result.BUSY;
            case COOLDOWN -> Result.COOLDOWN;
            case INSUFFICIENT_RESOURCE -> Result.INSUFFICIENT_RESOURCE;
            case RESOURCE_UNAVAILABLE -> Result.RESOURCE_UNAVAILABLE;
            case RESOURCE_ERROR -> Result.RESOURCE_ERROR;
            case INVALID_CASTER -> Result.INVALID_CASTER;
            case INVALID_TARGET -> Result.INVALID_TARGET;
            case CLOSED -> Result.CLOSED;
            case NOT_AUTHORIZED -> Result.NOT_AUTHORIZED;
        };
    }

    @Override
    public boolean interrupt(UUID caster) {
        checkOpen();
        return !events.delivering() && engine.interrupt(Objects.requireNonNull(caster));
    }

    @Override
    public boolean cancel(UUID caster) {
        checkOpen();
        return !events.delivering() && engine.cancel(Objects.requireNonNull(caster));
    }

    @Override
    public boolean hasZone(UUID actor, String key) {
        checkOpen();
        return engine.hasZone(Objects.requireNonNull(actor), Objects.requireNonNull(key));
    }

    @Override
    public boolean endZone(UUID actor, String key, boolean expire) {
        checkOpen();
        return !events.delivering() && engine.endZone(Objects.requireNonNull(actor), Objects.requireNonNull(key), expire);
    }

    private Skill requireSkill(String skillId) {
        checkOpen();
        Skill skill = skillId == null ? null : catalog.get().get(skillId);
        if (skill == null) throw new IllegalArgumentException("Unknown skill: " + skillId);
        return skill;
    }

    @Override
    public long cooldownRemaining(UUID caster, String skillId) {
        requireSkill(skillId);
        return engine.cooldownRemaining(Objects.requireNonNull(caster), skillId);
    }

    @Override
    public double balance(UUID actor, String resourceId) {
        checkOpen();
        return engine.balance(Objects.requireNonNull(actor), Objects.requireNonNull(resourceId));
    }

    @Override
    public int stacks(UUID source, UUID target, String statusId) {
        checkOpen();
        return engine.stacks(Objects.requireNonNull(source), Objects.requireNonNull(target), Objects.requireNonNull(statusId));
    }

    @Override
    public Set<String> skillIds() {
        checkOpen();
        return Set.copyOf(catalog.get().keySet());
    }

    void close() {
        checkThread();
        List.copyOf(subscriptions).forEach(Subscription::close);
        ledger.clear();
        revisions.clear();
        engine = null;
        metrics = null;
        catalog = null;
    }
}
