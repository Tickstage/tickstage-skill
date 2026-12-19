package dev.tickstage.skill.core;

import dev.tickstage.skill.core.combat.Attributes;
import dev.tickstage.skill.core.EffectExecutor.Power;
import dev.tickstage.skill.core.combat.Modifier;
import dev.tickstage.skill.core.status.StatusEngine;
import dev.tickstage.skill.core.status.StatusInstance;
import dev.tickstage.skill.core.projectile.Aim;
import dev.tickstage.skill.core.projectile.ProjectileEngine;
import dev.tickstage.skill.core.projectile.ProjectileWorld;
import dev.tickstage.skill.core.projectile.Vec3;
import dev.tickstage.skill.core.resource.ResourcePool;
import dev.tickstage.skill.core.resource.ResourcePort;
import dev.tickstage.skill.core.zone.ZoneEngine;
import dev.tickstage.skill.core.geometry.AreaTarget;
import dev.tickstage.skill.core.geometry.GroundPoint;
import dev.tickstage.skill.core.motion.MotionEngine;
import dev.tickstage.skill.core.motion.MotionSpec;
import dev.tickstage.skill.core.control.Control;
import dev.tickstage.skill.core.control.ControlState;
import dev.tickstage.skill.core.object.ObjectEngine;
import dev.tickstage.skill.core.object.ObjectEvent;
import dev.tickstage.skill.core.object.ObjectSnapshot;
import dev.tickstage.skill.core.variable.Variables;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Single-threaded simulation. The host drives time one tick at a time.
 * Each caster owns at most one cast, with at most one scheduled continuation.
 */
public final class SkillEngine implements AutoCloseable {
    private final CombatWorld world;
    private final Reservations reservations;
    private final Attributes attributes;
    private final EffectExecutor effects;
    private final ResourcePort resources;
    private final ProjectileWorld space;
    private final ProjectileEngine flights;
    private final ZoneEngine zones;
    private final ObjectEngine objects;
    private final int objectBudget;
    private int objectWork;
    private long objectRejections;
    private final Map<UUID, Map<String, Variables.Owner>> owners = new HashMap<>();
    private final MotionEngine motions;
    private final ControlState controls = new ControlState();
    private final StatusEngine statuses = new StatusEngine(new StatusEffects());
    private final Map<UUID, Cast> active = new HashMap<>();
    private final Map<Long, LinkedHashSet<Cast>> schedule = new HashMap<>();
    // Empty id is reserved. A valid skill id is never empty.
    private static final String RECOVERY = "";
    private final Cooldowns cooldowns = new Cooldowns();
    private long now;
    private long releases;
    private int pending;
    private final Object identity = new Object();
    private final java.util.LinkedHashMap<UUID, CastHandle> latest = new java.util.LinkedHashMap<>();
    private final CombatDispatch dispatch = new CombatDispatch();
    private final Set<Observer> observers = new LinkedHashSet<>();
    private final ArrayDeque<CastStatus> transitions = new ArrayDeque<>();
    private boolean notifying;

    private static final class Observer {
        final UUID owner;
        final Consumer<CastStatus> listener;

        Observer(UUID owner, Consumer<CastStatus> listener) {
            this.owner = owner;
            this.listener = listener;
        }
    }

    /** Observe future timeline transitions synchronously. Null owner selects every caster.
     * The returned action removes this registration only. Callbacks are read-only. */
    public Runnable observeCasts(UUID owner, Consumer<CastStatus> listener) {
        if (dispatch.closed()) throw new IllegalStateException("Skill engine closed");
        var observer = new Observer(owner, Objects.requireNonNull(listener));
        observers.add(observer);
        return () -> observers.remove(observer);
    }

    private void publish(Cast cast) {
        if (!cast.admitted || observers.isEmpty() || dispatch.closed()) return;
        // Avoid counting derived instances for casts that no controller observes.
        boolean interested = false;
        for (var observer : observers) {
            if (observer.owner == null || observer.owner.equals(cast.caster)) {
                interested = true;
                break;
            }
        }
        if (!interested) return;
        transitions.addLast(status(cast.handle));
        // A host callback may synchronously detach another actor. Finish this snapshot
        // for every subscriber before processing transitions caused by the detach.
        if (notifying) return;
        notifying = true;
        dispatch.enter();
        try {
            while (!transitions.isEmpty()) {
                var event = transitions.removeFirst();
                var handle = event.handle();
                for (var observer : List.copyOf(observers)) {
                    if (observer.owner != null && !observer.owner.equals(handle.owner())) continue;
                    if (!observers.contains(observer)) continue;
                    try {
                        observer.listener.accept(event);
                    } catch (RuntimeException | LinkageError error) {
                        report(handle.owner(), handle.skillId(), new IllegalStateException("Cast listener failed", error));
                    }
                }
            }
        } finally {
            transitions.clear();
            dispatch.leave();
            notifying = false;
        }
    }

    public SkillEngine(CombatWorld world) {
        this(world, new ResourcePool(Map.of()));
    }

    public SkillEngine(CombatWorld world, ResourcePort resources) {
        this(world, resources, CombatLimits.DEFAULT);
    }

    public SkillEngine(CombatWorld world, ResourcePort resources, CombatLimits limits) {
        this(world, resources, limits, event -> {});
    }

    /** Use ObjectEvents for bounded deferred delivery. Observers must not mutate the simulation. */
    public SkillEngine(CombatWorld world, ResourcePort resources, CombatLimits limits,
                       java.util.function.Consumer<ObjectEvent> listener) {
        objectBudget = limits.objectWorkPerTick();
        objects = new ObjectEngine(limits.objects(), limits.objectsPerOwner(), limits.movingObjects(), listener);
        reservations = new Reservations(limits);
        this.resources = Objects.requireNonNull(resources);
        this.world = Objects.requireNonNull(world);
        attributes = new Attributes(world::attribute);
        motions = new MotionEngine(world.motionWorld());
        effects = new EffectExecutor(world, dispatch, attributes, resources, statuses, motions, this::rooted, this::currentTick);
        zones = new ZoneEngine(world, zoneEffects(Power.BASE, AreaTarget.ENEMIES, null));
        space = world.projectileWorld();
        flights = space == null ? null : new ProjectileEngine(space, this::projectileContact);
    }

    private boolean objectImpact(UUID owner, UUID target, String skill, double amount, long id,
                                 dev.tickstage.skill.core.object.ObjectSpec spec, Variables frame, int level) {
        if (projectileContact(target) != ProjectileEngine.Contact.HIT) return false;
        long castId = objects.castOf(id);
        boolean applied = effects.objectImpact(owner, target, skill, amount, castId, id,
                () -> objects.current(id) && dispatch.current(owner, owner, target)
                        && world.active(owner) && world.active(target));
        if (applied && !spec.onDamage().isEmpty() && objects.current(id)) {
            var source = new EffectExecutor.Source() {
                public boolean running() { return objects.current(id); }
                public boolean permitsHealing() { return true; }
            };
            try {
                effects.batch(owner, owner, target, skill, source, new Power(level, 1, frame, castId),
                        null, null).runObjectReaction(spec.onDamage());
            } catch (RuntimeException error) {
                report(owner, skill, error);
            }
        }
        return applied;
    }

    private ProjectileEngine.Contact projectileContact(UUID victim) {
        if (controls.size() == 0) return ProjectileEngine.Contact.HIT;
        if (controlled(victim, Control.REFLECT_PROJECTILES)) return ProjectileEngine.Contact.REFLECT;
        if (controlled(victim, Control.BLOCK_PROJECTILES)) return ProjectileEngine.Contact.BLOCK;
        return ProjectileEngine.Contact.HIT;
    }

    public int stacks(UUID source, UUID target, String statusId) {
        return statuses.stacks(source, target, statusId);
    }

    public double balance(UUID actor, String id) { return resources.amount(actor, id, now); }

    public int activeProjectiles() { return flights == null ? 0 : flights.size(); }
    public boolean controlled(UUID actor, Control control) { return controls.has(actor, control); }
    public int activeControls() { return controls.size(); }
    public int movementControls() { return controls.movementCount(); }

    private boolean cannotCast(UUID actor) {
        return controlled(actor, Control.SILENCE) || controlled(actor, Control.STUN);
    }

    private boolean rooted(UUID actor) {
        return controlled(actor, Control.ROOT) || controlled(actor, Control.STUN);
    }

    public int activeMotions() { return motions.size(); }
    /** A bounded snapshot for renderers. Omitting a pose has no effect on gameplay. */
    public List<ObjectEngine.Pose> movingObjects(int limit) { return objects.poses(limit); }
    public int activeObjects() { return objects.size(); }
    public List<ObjectSnapshot> objects(UUID owner, String group) { return objects.snapshots(owner, group); }
    public int activeZones() { return zones.size(); }

    public boolean hasZone(UUID actor, String key) { return zones.has(actor, key); }

    /** Explicit host control. Detonation callbacks cannot recursively end another zone. */
    public boolean endZone(UUID actor, String key, boolean expire) {
        if (dispatch.closed() || dispatch.busy()) return false;
        dispatch.enter();
        try {
            return zones.end(actor, key, expire);
        } finally {
            dispatch.leave();
        }
    }
    public int activeStatuses() { return statuses.size(); }

    public Attributes attributes() { return attributes; }
    public long currentTick() { return now; }
    public long capacityRejections() { return reservations.rejected() + objectRejections; }
    /** Lifetime count of skills past preparation and payment, including delayed releases. */
    public long releases() { return releases; }
    public int activeCasts() { return active.size(); }
    public int pendingTasks() { return pending; }

    public long cooldownRemaining(UUID caster, String skillId) {
        return cooldowns.remaining(caster, skillId, now);
    }

    /** Callbacks may interrupt, forget or close. Recursive casts are rejected. */
    public CastResult cast(UUID caster, UUID target, Skill skill) {
        return cast(caster, target, skill, 1);
    }

    /** A trusted caller chooses the level. All levels share the same cooldown and resource costs. */
    public CastResult cast(UUID caster, UUID target, Skill skill, int level) {
        return begin(caster, target, null, skill, level, null);
    }

    /** Recheck host authorization at admission and every preparation boundary before payment.
     * Once released, delayed effects no longer consult the host policy. */
    public CastResult castChecked(UUID caster, UUID target, Skill skill, int level, BooleanSupplier permit) {
        return begin(caster, target, null, skill, level, Objects.requireNonNull(permit));
    }

    /** Cast at a specific surface without rotating the caster. The host still verifies reachability. */
    public CastResult castAt(UUID caster, GroundPoint point, Skill skill, int level) {
        return beginAt(caster, point, skill, level, null);
    }

    /** Explicit ground target with the same pre-payment policy as castChecked. */
    public CastResult castAtChecked(UUID caster, GroundPoint point, Skill skill, int level, BooleanSupplier permit) {
        return beginAt(caster, point, skill, level, Objects.requireNonNull(permit));
    }

    private CastResult beginAt(UUID caster, GroundPoint point, Skill skill, int level, BooleanSupplier permit) {
        if (dispatch.closed()) return CastResult.CLOSED;
        if (point == null || !skill.pointTarget()) return CastResult.INVALID_TARGET;
        return begin(caster, null, point, skill, level, permit);
    }

    private CastResult begin(UUID caster, UUID target, GroundPoint point, Skill skill, int level,
                             BooleanSupplier permit) {
        if (dispatch.closed()) return CastResult.CLOSED;
        Objects.requireNonNull(skill);
        if (level < 1 || level > skill.maxLevel())
            throw new IllegalArgumentException("Expected level in 1.." + skill.maxLevel());
        if (dispatch.busy() || active.containsKey(caster)) return CastResult.BUSY;
        if (caster == null) return CastResult.INVALID_CASTER;
        if (cannotCast(caster)) return CastResult.CONTROLLED;
        if (skill.selfTarget()) {
            if (target != null && !caster.equals(target)) return CastResult.INVALID_TARGET;
            target = caster;
        }
        if (skill.needsNoEntity()) {
            if (target != null) return CastResult.INVALID_TARGET;
        } else if (target == null || skill.allyTarget() && caster.equals(target)) return CastResult.INVALID_TARGET;
        if (cooldownRemaining(caster, skill.id()) > 0) return CastResult.COOLDOWN;
        if (recoveryRemaining(caster) > 0) return CastResult.RECOVERING;
        var claim = reservations.acquire(skill, active.size(), activeProjectiles(), activeZones());
        if (claim == null) return CastResult.CAPACITY;
        if (claim.needsFlights() && flights == null) {
            claim.release();
            return CastResult.COMBAT_UNAVAILABLE;
        }
        Cast cast = new Cast(caster, target, skill, claim, level, permit);
        cast.point = point;
        active.put(caster, cast);
        latest.putLast(caster, cast.handle);
        if (latest.size() > 4096) latest.pollFirstEntry();
        dispatch.enter();
        try {
            return advance(cast, true);
        } finally {
            dispatch.leave();
        }
    }

    public long recoveryRemaining(UUID actor) { return cooldowns.remaining(actor, RECOVERY, now); }

    /** The current preparation or timeline, excluding independent effects. Null when idle. */
    public String activeSkillId(UUID caster) {
        Cast cast = active.get(caster);
        return cast == null ? null : cast.skill.id();
    }

    public boolean preparing(UUID actor, String skillId) {
        var cast = active.get(actor);
        return cast != null && !cast.released && cast.skill.id().equals(skillId);
    }

    public long chargeTicks(UUID actor) {
        var cast = active.get(actor);
        return cast == null || cast.chargeStart < 0 || cast.released ? -1 : now - cast.chargeStart;
    }

    /** Early input leaves the scheduled automatic release intact. */
    public CastResult release(UUID caster) {
        if (dispatch.closed()) return CastResult.CLOSED;
        if (dispatch.busy()) return CastResult.BUSY;
        long held = chargeTicks(caster);
        if (held < 0) return CastResult.NOT_CHARGING;
        var cast = active.get(caster);
        if (held < cast.skill.charge().minTicks()) return CastResult.TOO_EARLY;
        unschedule(cast);
        dispatch.enter();
        try {
            return advance(cast, false);
        } finally {
            dispatch.leave();
        }
    }

    public void tick() {
        if (dispatch.closed() || dispatch.busy()) return;
        dispatch.enter();
        try {
            effects.pruneFx();
            objectWork = 0;
            cooldowns.expire(++now);
            try {
                resources.tick(now);
            } catch (RuntimeException failure) {
                System.getLogger(SkillEngine.class.getName()).log(System.Logger.Level.WARNING,
                        "Resource maintenance failed", failure);
            }
            motions.tick();
            statuses.tick();
            zones.tick();
            objects.tick();
            objects.move(world, this::objectImpact);
            if (flights != null) flights.tick();
            var due = schedule.get(now);
            // A callback can remove other entries, including all remaining work.
            while (!dispatch.closed() && due != null && !due.isEmpty()) {
                Cast cast = due.removeFirst();
                pending--;
                cast.due = 0;
                advance(cast, false);
            }
            schedule.remove(now);
        } finally {
            dispatch.leave();
        }
    }

    /** Recent admission lookup for synchronous adapters. Keep the returned handle for future queries. */
    public CastHandle lastCast(UUID owner) { return latest.get(owner); }

    public CastStatus status(CastHandle handle) {
        if (handle == null || !handle.belongsTo(identity) || dispatch.closed()) return null;
        UUID actor = handle.owner();
        long id = handle.id();
        return new CastStatus(handle, handle.phase, handle.result, objects.countCast(actor, id),
                zones.countCast(actor, id), flights == null ? 0 : flights.countCast(actor, id),
                effects.activeFx(actor, id), handle.releasedAt, handle.endedAt);
    }

    /** Explicit controller reset. Refuse nested cleanup from callbacks during combat dispatch. */
    public boolean clearCast(CastHandle handle) {
        if (dispatch.closed() || dispatch.busy() || handle == null || !handle.belongsTo(identity)) return false;
        dispatch.enter();
        try {
            UUID actor = handle.owner();
            long id = handle.id();
            Cast cast = active.get(actor);
            boolean stopped = cast != null && cast.handle == handle && cancel(actor);
            int removed = objects.clearCast(actor, id) + zones.clearCast(actor, id)
                    + (flights == null ? 0 : flights.clearCast(actor, id)) + effects.stopFx(actor, id);
            return stopped || removed > 0;
        } finally { dispatch.leave(); }
    }

    /** Pack teardown scans only live instances. Cooldowns and settled gameplay remain intact.
     * The host must run this outside combat dispatch, before retiring any resource definitions. */
    public int clearSkills(Set<String> ids) {
        var selected = Set.copyOf(ids);
        if (selected.isEmpty()) return 0;
        if (dispatch.closed() || dispatch.busy()) throw new IllegalStateException("Cannot unload skills during dispatch or after close");
        dispatch.enter();
        try {
            int removed = 0;
            for (var cast : List.copyOf(active.values()))
                if (selected.contains(cast.skill.id()) && cancelInternal(cast.caster)) removed++;
            return removed + objects.clearSkills(selected) + zones.clearSkills(selected)
                    + (flights == null ? 0 : flights.clearSkills(selected)) + effects.clearSkills(selected)
                    + statuses.clearSkills(selected) + motions.clearSkills(selected);
        } finally { dispatch.leave(); }
    }

    public int clearOwned(UUID owner) {
        Objects.requireNonNull(owner);
        if (dispatch.closed() || dispatch.busy()) return 0;
        dispatch.enter();
        try {
            int stopped = cancel(owner) ? 1 : 0;
            return stopped + objects.clearOwned(owner) + zones.clearOwned(owner)
                    + (flights == null ? 0 : flights.clearOwned(owner)) + effects.stopFx(owner, 0);
        } finally { dispatch.leave(); }
    }

    public boolean interrupt(UUID caster) {
        if (notifying) return false;
        Cast cast = active.get(caster);
        if (cast == null || !cast.skill.interruptible()) return false;
        cast.handle.phase = CastStatus.Phase.INTERRUPTED;
        finish(cast);
        return true;
    }

    /** Force cancellation even for uninterruptible casts. Retains cooldowns. */
    public boolean cancel(UUID actor) {
        return !notifying && cancelInternal(actor);
    }

    private boolean cancelInternal(UUID actor) {
        Cast cast = active.get(actor);
        if (cast == null) return false;
        cast.handle.phase = CastStatus.Phase.CANCELLED;
        finish(cast);
        return true;
    }

    /** Death, disconnect or world change invalidates effects but must not reset cooldowns. */
    public void detach(UUID actor) { removeActor(actor, false); }

    /** Permanently discard a combatant, including its cooldowns and resource account. */
    public void forget(UUID actor) { removeActor(actor, true); }

    private void removeActor(UUID actor, boolean permanent) {
        dispatch.enter();
        try {
            dispatch.detach(actor);
            cancelInternal(actor);
            motions.forget(actor);
            statuses.forget(actor);
            zones.forget(actor);
            objects.detach(actor);
            effects.stopFx(actor, 0);
            owners.remove(actor);
            if (flights != null) flights.forget(actor);
            attributes.clearActor(actor);
            if (permanent) {
                cooldowns.forget(actor);
                resources.forget(actor);
            }
        } finally {
            dispatch.leave();
        }
    }

    @Override
    public void close() {
        if (dispatch.closed()) return;
        dispatch.close();
        observers.clear();
        transitions.clear();
        // Stopping a visual may dispatch a synchronous host callback.
        for (Cast cast : List.copyOf(active.values())) finish(cast);
        schedule.clear();
        cooldowns.clear();
        motions.close();
        objects.close();
        effects.stopFx(null, 0);
        // A synchronous shutdown inside an accepted cast can precede the adapter reading its receipt.
        var receipt = latest.lastEntry();
        latest.clear();
        if (receipt != null) latest.put(receipt.getKey(), receipt.getValue());
        owners.clear();
        zones.close();
        statuses.close();
        controls.clear();
        if (flights != null) flights.close();
        attributes.clear();
        pending = 0;
        resources.clear();
    }

    private void finish(Cast cast) {
        if (active.remove(cast.caster, cast)) {
            cast.handle.endedAt = now;
            cast.claim.release();
            unschedule(cast);
            cast.stopFx();
            publish(cast);
        }
    }

    private void unschedule(Cast cast) {
        if (cast.due == 0) return;
        var bucket = schedule.get(cast.due);
        bucket.remove(cast);
        if (bucket.isEmpty()) schedule.remove(cast.due);
        pending--;
        cast.due = 0;
    }

    private CastResult advance(Cast cast, boolean initial) {
        CastResult result = CastResult.INVALID_TARGET;
        try {
            result = advanceStep(cast, initial);
            return result;
        } finally {
            if (cast.running() && cast.due == 0) {
                cast.handle.result = result;
                cast.handle.phase = result == CastResult.ACCEPTED && !cast.failed
                        ? CastStatus.Phase.ENDED : CastStatus.Phase.FAILED;
                finish(cast);
            }
        }
    }

    private CastResult advanceStep(Cast cast, boolean initial) {
        try {
            if (!cast.released) {
                boolean windup = initial && cast.skill.windupTicks() > 0;
                var charge = cast.skill.charge();
                boolean preparing = windup || charge != null && cast.chargeStart < 0;
                // Stop before final validation and payment. Removal callbacks can cancel the cast.
                if (!preparing) cast.stopFx();
                if (!cast.alive(cast.caster)) return CastResult.INVALID_CASTER;
                if (cast.skill.pointTarget()) {
                    if (cast.point == null) {
                        cast.point = world.pickGround(cast.caster, cast.skill.range()).orElse(null);
                        if (cast.point == null || !cast.running() || !world.pointActive(cast.caster, cast.point))
                            return CastResult.INVALID_TARGET;
                    } else if (!world.canReachGround(cast.caster, cast.point, cast.skill.range())) {
                        return CastResult.INVALID_TARGET;
                    }
                } else if (cast.skill.aimTarget()) {
                    if (!cast.captureAim()) return CastResult.INVALID_TARGET;
                    if (cast.claim.needsDash) {
                        if (rooted(cast.caster)) return CastResult.CONTROLLED;
                        if (!motions.canDash(cast.caster, cast.aim.direction())) return CastResult.INVALID_TARGET;
                    }
                } else if (!cast.alive(cast.target)) return CastResult.INVALID_TARGET;
                if (cast.skill.allyTarget()) {
                    if (!world.areas().allied(cast.caster, cast.caster)) return CastResult.PARTY_UNAVAILABLE;
                    if (!cast.canAssist()) return CastResult.INVALID_TARGET;
                } else if (cast.skill.target() == Skill.Target.ENEMY && !world.canTarget(cast.caster, cast.caster, cast.target, cast.skill.range()))
                    return CastResult.INVALID_TARGET;
                if (!cast.running()) return CastResult.INVALID_TARGET;
                try {
                    if (!world.combatAvailable(cast.skill, cast.caster, cast.target) || !cast.running()) return CastResult.COMBAT_UNAVAILABLE;
                } catch (RuntimeException error) {
                    report(cast.caster, cast.skill.id(), error);
                    return CastResult.COMBAT_UNAVAILABLE;
                }
                if (!cast.skill.extensions().isEmpty()) {
                    try {
                        for (var required : cast.skill.extensions())
                            if (!world.extensionAvailable(required) || !cast.running()) return CastResult.EXTENSION_UNAVAILABLE;
                    } catch (RuntimeException failure) {
                        report(cast.caster, cast.skill.id(), failure);
                        return CastResult.EXTENSION_UNAVAILABLE;
                    }
                }
                if (cast.permit != null) {
                    try {
                        if (!cast.permit.getAsBoolean() || !cast.running()) return CastResult.NOT_AUTHORIZED;
                    } catch (RuntimeException failure) {
                        report(cast.caster, cast.skill.id(), failure);
                        return CastResult.NOT_AUTHORIZED;
                    }
                }
                // Recheck at the payment boundary. Other actors may have filled the world during windup.
                Action operation = cast.skill.plan().objectAction;
                if (operation instanceof Action.Spawn spawn && spawn.spec().motion() != null) {
                    if (space == null) return CastResult.COMBAT_UNAVAILABLE;
                    cast.spawnCenter = space.position(cast.caster).orElse(null);
                    if (cast.spawnCenter == null || !cast.running()) return CastResult.INVALID_CASTER;
                }
                // Command dispatch scans the owner's index, including unrelated groups.
                int work = operation instanceof Action.Spawn spawn ? spawn.count()
                        : operation instanceof Action.Command ? objects.size(cast.caster) : 0;
                if ((!preparing && work > objectBudget - objectWork) ||
                        operation instanceof Action.Spawn spawn && !objects.canSpawn(cast.caster, spawn.count(), spawn.spec())) {
                    objectRejections++;
                    return CastResult.CAPACITY;
                }
                if (operation instanceof Action.Command command) {
                    if (!objects.canCommand(cast.caster, command.group(), command.verb(), cast.target))
                        return CastResult.NO_OBJECT;
                    double range = objects.seekRange(cast.caster, command.group(), command.verb(), cast.target);
                    if (Double.isFinite(range) && (cast.skill.target() != Skill.Target.ENEMY ||
                            range < cast.skill.range() && !world.canTarget(cast.caster, cast.caster, cast.target, range)
                            || !cast.running())) return CastResult.INVALID_TARGET;
                }
                boolean needsParty = cast.claim.needsParty;
                if (operation instanceof Action.EndZone end) {
                    if (!zones.has(cast.caster, end.key())) return CastResult.NO_ZONE;
                    needsParty |= end.expire() && zones.friendly(cast.caster, end.key());
                }
                if (needsParty && (!world.areas().allied(cast.caster, cast.caster) || !cast.running()))
                    return CastResult.PARTY_UNAVAILABLE;
                // A leading set/add sequence can fail on arithmetic or the shared owner key limit.
                // Evaluate it once against isolated frames, without mutating live state on rejection.
                Variables staged = null;
                if (!preparing && cast.skill.release().getFirst() instanceof Action.Write) {
                    staged = cast.power.variables().copy();
                    var prefix = effects.batch(cast.caster, cast.caster, cast.target, cast.skill.id(), cast,
                            new Power(cast.power.level(), 1, staged), null, cast.point);
                    try {
                        while (cast.index < cast.skill.release().size()
                                && cast.skill.release().get(cast.index) instanceof Action.Write write) {
                            prefix.apply(write);
                            if (!prefix.getAsBoolean()) return CastResult.INVALID_CASTER;
                            cast.index++;
                        }
                    } catch (RuntimeException error) {
                        report(cast.caster, cast.skill.id(), error);
                        return CastResult.VARIABLE_ERROR;
                    }
                }
                try {
                    if (!resources.available() || !cast.running()) return CastResult.RESOURCE_UNAVAILABLE;
                    if (!cast.skill.cost().isEmpty()) {
                        var cost = cast.skill.cost();
                        boolean paid = preparing ? resources.canPay(cast.caster, cost, now)
                                : resources.pay(cast.caster, cost, now);
                        if (!paid) return CastResult.INSUFFICIENT_RESOURCE;
                        if (!cast.running()) return CastResult.INVALID_CASTER;
                    }
                } catch (RuntimeException error) {
                    report(cast.caster, cast.skill.id(), error);
                    return CastResult.RESOURCE_ERROR;
                }
                if (initial && preparing && cast.skill.preparation().fx() != null) {
                    cast.startFx();
                    if (!cast.running()) return CastResult.INVALID_CASTER;
                }
                // Only successful admissions produce a stream. Rejections have no public handle.
                if (initial) {
                    cast.admitted = true;
                    publish(cast);
                    if (!cast.running()) return CastResult.ACCEPTED;
                }
                if (windup) {
                    cast.scheduleAfter(cast.skill.windupTicks());
                    return CastResult.ACCEPTED;
                }
                if (charge != null) {
                    if (cast.chargeStart < 0) {
                        cast.chargeStart = now;
                        cast.scheduleAfter(charge.maxTicks());
                        return CastResult.ACCEPTED;
                    }
                    cast.power = new Power(cast.power.level(), charge.scale(now - cast.chargeStart), cast.power.variables(), cast.handle.id());
                }
                if (staged != null) cast.power.variables().commitWritesFrom(staged);
                objectWork += work;
                cast.released = true;
                cast.handle.phase = CastStatus.Phase.RELEASED;
                cast.handle.releasedAt = now;
                releases++;
                cooldowns.start(cast.caster, RECOVERY, now, cast.skill.recoveryTicks());
                cooldowns.start(cast.caster, cast.skill.id(), now, cast.skill.cooldownTicks());
                publish(cast);
                if (!cast.running()) return CastResult.ACCEPTED;
            } else if (cast.skill.aimTarget() && !cast.captureAim()) {
                // A released volley never reuses a stale pose if the actor becomes unavailable.
                return CastResult.ACCEPTED;
            }
            cast.execute();
            return CastResult.ACCEPTED;
        } catch (RuntimeException error) {
            report(cast.caster, cast.skill.id(), error);
            cast.failed = true;
            return cast.released ? CastResult.ACCEPTED : CastResult.INVALID_TARGET;
        }
    }

    private final class StatusEffects implements StatusEngine.Listener {
        private String key(StatusInstance status) {
            return "status:" + status.source() + ":" + status.definition().id();
        }

        @Override public void changed(StatusInstance status) {
            // Publish modifiers before interrupting: stopping a visual can synchronously
            // end this very status. No contributions may be written after that callback.
            var modifiers = status.definition().modifiers();
            if (!modifiers.isEmpty()) {
                int count = status.stacks();
                attributes.replace(status.target(), key(status), modifiers.stream()
                        .map(m -> new Modifier(m.key(), m.add() * count, Math.pow(m.multiplier(), count)))
                        .toList());
            }
            if (status.definition().controls().isEmpty()) return;
            int before = movementControls();
            controls.changed(status);
            if (rooted(status.target())) motions.stop(status.target());
            if (cannotCast(status.target())) interrupt(status.target());
            if (before == 0 && movementControls() > 0) notifyMovement();
        }

        @Override public void ended(StatusInstance status) {
            if (!status.definition().modifiers().isEmpty()) attributes.remove(status.target(), key(status));
            int before = movementControls();
            if (!status.definition().controls().isEmpty()) controls.ended(status);
            if (before > 0 && movementControls() == 0) notifyMovement();
        }

        @Override public void damage(StatusInstance status, Action.Damage effect, boolean periodic) {
            effects.statusDamage(status, effect, periodic);
        }

        @Override public void onError(StatusInstance status, RuntimeException error) {
            world.onError(status.source(), status.definition().id(), error);
        }
    }

    private void notifyMovement() {
        try {
            world.movementControlsChanged();
        } catch (RuntimeException error) {
            System.getLogger(SkillEngine.class.getName()).log(System.Logger.Level.WARNING,
                    "Control listener update failed", error);
        }
    }

    private void report(UUID caster, String id, RuntimeException error) {
        try {
            world.onError(caster, id, error);
        } catch (RuntimeException ignored) {
            // A broken diagnostic callback must not stop combat.
        }
    }

    private final class Cast implements EffectExecutor.Source {
        final UUID caster;
        final UUID target;
        final Skill skill;
        final CastHandle handle;
        boolean admitted;
        boolean failed;
        final Reservations.Claim claim;
        final BooleanSupplier permit;
        long due;
        boolean released;
        long chargeStart = -1;
        UUID preparationFx;
        Power power;
        Aim aim;
        GroundPoint point;
        Vec3 spawnCenter;
        int index;
        int iteration;
        Set<UUID> excluded;
        UUID previous;

        Cast(UUID caster, UUID target, Skill skill, Reservations.Claim claim, int level, BooleanSupplier permit) {
            handle = new CastHandle(identity, caster, skill.id(), now);
            this.permit = permit;
            if (skill.plan().variables) {
                String id = skill.id();
                String namespace = id.contains(":") ? id.substring(0, id.indexOf(':')) : "";
                Variables vars = skill.plan().owner ? Variables.forCast(owners
                        .computeIfAbsent(caster, ignored -> new HashMap<>())
                        .computeIfAbsent(namespace, ignored -> new Variables.Owner())) : new Variables();
                this.power = new Power(level, 1, vars, handle.id());
            } else this.power = new Power(level, 1, null, handle.id());
            this.claim = claim;
            this.caster = caster;
            this.target = target;
            this.skill = skill;
        }

        void startFx() {
            var fx = skill.preparation().fx();
            UUID anchor = fx.at() == Action.Fx.Anchor.TARGET ? target : caster;
            try {
                preparationFx = fx.at() == Action.Fx.Anchor.POINT
                        ? world.pointFx(fx, caster, point, true) : world.startPreparationFx(fx, caster, anchor);
                if (!running()) stopFx();
            } catch (RuntimeException failure) {
                report(caster, skill.id(), failure);
            }
        }

        void stopFx() {
            if (preparationFx == null) return;
            UUID instance = preparationFx;
            preparationFx = null;
            // A direct interrupt or detach can originate outside the tick/cast dispatch guard.
            dispatch.enter();
            try {
                world.stopPreparationFx(instance);
            } catch (RuntimeException failure) {
                report(caster, skill.id(), failure);
            } finally {
                dispatch.leave();
            }
        }

        @Override public boolean permitsHealing() { return !skill.allyTarget() || canAssist(); }

        @Override public boolean running() {
            return active.get(caster) == this;
        }

        boolean alive(UUID actor) {
            return running() && world.active(actor) && running() && dispatch.current(actor);
        }

        void scheduleAfter(int ticks) {
            due = now + ticks;
            schedule.computeIfAbsent(due, ignored -> new LinkedHashSet<>()).add(this);
            pending++;
        }

        boolean captureAim() {
            aim = world.aim(caster).orElse(null);
            return aim != null && running();
        }

        boolean canAssist() {
            return world.canAssist(caster, target, skill.range()) && running();
        }

        void execute() {
            while (index < skill.release().size() && alive(caster) && (skill.needsNoEntity() || alive(target))) {
                if (point != null && (!world.pointActive(caster, point) || !running())) return;
                if (skill.allyTarget() && !canAssist()) return;
                switch (skill.release().get(index)) {
                    case Action.Delay delay -> {
                        index++;
                        scheduleAfter(delay.ticks());
                        return;
                    }
                    case Action.Spawn spawn -> {
                        if (!objects.spawn(caster, spawn.spec(), spawn.count(),
                                power.variables() == null ? new Variables() : power.variables(), skill.id(), spawnCenter, space, handle.id(), power.level())) return;
                    }
                    case Action.Command cmd -> objects.command(caster, cmd.group(), cmd.verb(), target);
                    case Action.EndZone end -> zones.end(caster, end.key(), end.expire());
                    case Action.Zone zone -> {
                        claim.createZone();
                        var spec = zone.spec();
                        if (point != null)
                            zones.createAt(caster, point, skill.id(), spec, zoneEffects(power.snapshot(), spec.target(), point), handle.id());
                        else zones.create(caster, target, skill.id(), spec, zoneEffects(power.snapshot(), spec.target(), null), handle.id());
                    }
                    case Action.Area area -> {
                        UUID center = point != null || area.atCaster() ? caster : target;
                        var query = world.areas();
                        List<UUID> targets;
                        if (point != null) targets = query.atPoint(caster, point, area.shape(), area.limit(), area.sight(), area.target());
                        else if (aim != null) targets = query.aimed(caster, aim, area.shape(), area.limit(), area.sight(), area.target());
                        else targets = area.target().select(query, caster, center, target, area.shape(), area.limit(), area.sight());
                        for (var victim : targets) {
                            if (!alive(caster)) return;
                            if (!alive(victim)) continue;
                            effects.batch(caster, center, victim, skill.id(), this, power, area.target(), point)
                                    .run(area.effects());
                        }
                    }
                    case Action.Repeat repeat -> {
                        if (!effects(repeat.effects(), caster, target)) return;
                        if (++iteration < repeat.count()) {
                            scheduleAfter(repeat.intervalTicks());
                            return;
                        }
                    }
                    case Action.Chain chain -> {
                        if (!jump(chain)) return;
                    }
                    case Action action -> {
                        if (!effect(action, caster, target)) return;
                    }
                }
                iteration = 0;
                index++;
            }
        }

        // True resumes the parent sequence immediately. False yields or ends the cast.
        boolean jump(Action.Chain chain) {
            UUID from = caster;
            UUID current = target;
            if (excluded == null) {
                excluded = new HashSet<>();
                excluded.add(caster);
            } else {
                from = previous;
                if (!alive(from)) return false;
                var next = world.nearestEnemy(caster, from, chain.radius(), Set.copyOf(excluded));
                if (!running()) return false;
                if (next.isEmpty() || excluded.contains(next.get())) {
                    excluded = null;
                    return true;
                }
                current = next.get();
                if (!alive(caster) || !alive(current)) return false;
            }
            excluded.add(current);
            if (!effects(chain.effects(), from, current)) return false;
            if (++iteration < chain.maxTargets()) {
                previous = current;
                scheduleAfter(chain.intervalTicks());
                return false;
            }
            excluded = null;
            return true;
        }

        boolean effects(List<Action> actions, UUID from, UUID current) {
            for (Action action : actions) {
                if (!effect(action, from, current)) return false;
            }
            return true;
        }

        boolean effect(Action action, UUID from, UUID current) {
            if (action instanceof Action.Projectile shot) {
                claim.launch();
                launch(caster, current, skill.id(), shot, power.snapshot(), aim);
            } else if (aim != null && action instanceof Action.Motion move) {
                if (rooted(caster) || !motions.startDash(caster, aim.direction(), move.spec(), skill.id())) return false;
            } else {
                effects.batch(caster, from, current, skill.id(), this, power,
                        skill.allyTarget() ? AreaTarget.ALLIES : null, point).apply(action);
            }
            return alive(caster) && (skill.needsNoEntity() || alive(current));
        }
    }

    // Capture release power without retaining a completed Cast or its scheduled actions.
    private ZoneEngine.Listener zoneEffects(Power power, AreaTarget selection, GroundPoint point) {
        return (zoneId, caster, target, center, skillId, actions) -> {
            if (zones.current(zoneId))
                effects.batch(caster, center, target, skillId, null, power, selection, point).run(actions);
        };
    }

    // Flights hold only their own program and origin skill id. Ending the cast
    // cannot cancel a released projectile or retain a completed cast's state.
    private void launch(UUID owner, UUID primary, String skillId, Action.Projectile shot, Power power, Aim aim) {
        if (flights == null) throw new IllegalStateException("Missing projectile world");
        Vec3 origin, direction;
        if (aim != null) {
            origin = aim.origin();
            direction = aim.offset(shot.yaw(), shot.pitch());
        } else {
            var start = space.position(owner);
            var end = space.position(primary);
            if (start.isEmpty() || end.isEmpty()) return;
            origin = start.get();
            direction = end.get().subtract(origin);
            if (direction.length() == 0) return;
        }
        flights.launch(owner, primary, origin, direction, shot.spec(), (source, victim) ->
                effects.batch(source, source, victim, skillId, null,
                        source.equals(owner) ? power : new Power(power.level(), power.scale(), power.variables()),
                        null, null).run(shot.onHit()), power.castId(), skillId);
    }
}
