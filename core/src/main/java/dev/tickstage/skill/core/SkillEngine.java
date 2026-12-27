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
import dev.tickstage.skill.core.geometry.AreaShape;
import dev.tickstage.skill.core.geometry.AreaTarget;
import dev.tickstage.skill.core.geometry.AreaQuery;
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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.Consumer;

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
    private final java.util.LinkedHashSet<Cast> warnings = new java.util.LinkedHashSet<>();
    private final Map<UUID, Cast> active = new HashMap<>();
    private final Map<Long, LinkedHashSet<Cast>> schedule = new HashMap<>();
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

    public Runnable observeCasts(UUID owner, Consumer<CastStatus> listener) {
        if (dispatch.closed()) throw new IllegalStateException("Skill engine closed");
        var observer = new Observer(owner, Objects.requireNonNull(listener));
        observers.add(observer);
        return () -> observers.remove(observer);
    }

    private void publish(Cast cast) {
        if (!cast.admitted || observers.isEmpty() || dispatch.closed()) return;
        boolean interested = false;
        for (var observer : observers) {
            if (observer.owner == null || observer.owner.equals(cast.caster)) {
                interested = true;
                break;
            }
        }
        if (!interested) return;
        transitions.addLast(status(cast.handle));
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

    public SkillEngine(CombatWorld world, ResourcePort resources, CombatLimits limits,
                       java.util.function.Consumer<ObjectEvent> listener) {
        objectBudget = limits.objectWorkPerTick();
        objects = new ObjectEngine(limits.objects(), limits.objectsPerOwner(), limits.movingObjects(), listener);
        reservations = new Reservations(limits);
        this.resources = Objects.requireNonNull(resources);
        this.world = Objects.requireNonNull(world);
        attributes = new Attributes(world::attribute);
        motions = new MotionEngine(world.motionWorld());
        zones = new ZoneEngine(world, zoneEffects(null, Power.BASE, AreaTarget.ENEMIES, null));
        effects = new EffectExecutor(world, dispatch, attributes, resources, statuses, motions, this::rooted, this::currentTick, zones);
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
    public List<ObjectEngine.Pose> movingObjects(int limit) { return objects.poses(limit); }
    public int activeObjects() { return objects.size(); }
    public List<ObjectSnapshot> objects(UUID owner, String group) { return objects.snapshots(owner, group); }
    public int activeZones() { return zones.size(); }

    public boolean hasZone(UUID actor, String key) { return zones.has(actor, key); }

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
    public long releases() { return releases; }
    public int activeCasts() { return active.size(); }
    public int pendingTasks() { return pending; }

    public long cooldownRemaining(UUID caster, String skillId) {
        return cooldowns.remaining(caster, skillId, now);
    }

    public CastResult cast(UUID caster, UUID target, Skill skill) {
        return cast(caster, target, skill, 1);
    }

    public CastResult cast(UUID caster, UUID target, Skill skill, int level) {
        return begin(caster, target, null, skill, level, null, ignored -> true);
    }

    public CastResult castChecked(UUID caster, UUID target, Skill skill, int level, BooleanSupplier permit) {
        return castChecked(caster, target, skill, level, permit, ignored -> true);
    }

    public CastResult castChecked(UUID caster, UUID target, Skill skill, int level, BooleanSupplier permit,
                                  Predicate<UUID> recipientPermit) {
        return begin(caster, target, null, skill, level, Objects.requireNonNull(permit),
                Objects.requireNonNull(recipientPermit));
    }

    public CastResult castAt(UUID caster, GroundPoint point, Skill skill, int level) {
        return beginAt(caster, point, skill, level, null, ignored -> true);
    }

    public CastResult castAtChecked(UUID caster, GroundPoint point, Skill skill, int level, BooleanSupplier permit) {
        return castAtChecked(caster, point, skill, level, permit, ignored -> true);
    }

    public CastResult castAtChecked(UUID caster, GroundPoint point, Skill skill, int level, BooleanSupplier permit,
                                  Predicate<UUID> recipientPermit) {
        return beginAt(caster, point, skill, level, Objects.requireNonNull(permit),
                Objects.requireNonNull(recipientPermit));
    }

    private CastResult beginAt(UUID caster, GroundPoint point, Skill skill, int level, BooleanSupplier permit,
                               Predicate<UUID> recipientPermit) {
        if (dispatch.closed()) return CastResult.CLOSED;
        if (point == null || !skill.pointTarget()) return CastResult.INVALID_TARGET;
        return begin(caster, null, point, skill, level, permit, recipientPermit);
    }

    private Cast trigger;

    public CastResult trigger(UUID caster, UUID target, GroundPoint point, Skill skill, int level,
                              BooleanSupplier permit, Predicate<UUID> recipients) {
        if (skill.preparation().animation() != null || skill.pointTarget() != (point != null) || skill.windupTicks() != 0 || skill.charge() != null
                || skill.recoveryTicks() != 0 || skill.release().stream().anyMatch(a -> a instanceof Action.Delay
                || a instanceof Action.Repeat)) return CastResult.INVALID_TARGET;
        return begin(caster, target, point, skill, level, Objects.requireNonNull(permit),
                Objects.requireNonNull(recipients), true);
    }

    private CastResult begin(UUID caster, UUID target, GroundPoint point, Skill skill, int level,
                             BooleanSupplier permit, Predicate<UUID> recipientPermit) {
        return begin(caster, target, point, skill, level, permit, recipientPermit, false);
    }

    private CastResult begin(UUID caster, UUID target, GroundPoint point, Skill skill, int level,
                             BooleanSupplier permit, Predicate<UUID> recipientPermit, boolean instant) {
        if (dispatch.closed()) return CastResult.CLOSED;
        Objects.requireNonNull(skill);
        if (level < 1 || level > skill.maxLevel())
            throw new IllegalArgumentException("Expected level in 1.." + skill.maxLevel());
        if (dispatch.busy() || !instant && active.containsKey(caster)) return CastResult.BUSY;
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
        if (!instant && recoveryRemaining(caster) > 0) return CastResult.RECOVERING;
        var claim = reservations.acquire(skill, instant ? 0 : active.size(), activeProjectiles(), activeZones());
        if (claim == null) return CastResult.CAPACITY;
        if (claim.needsFlights() && flights == null) {
            claim.release();
            return CastResult.COMBAT_UNAVAILABLE;
        }
        Cast cast;
        try {
            cast = new Cast(caster, target, skill, claim, level, permit, recipientPermit);
        } catch (RuntimeException failure) {
            claim.release();
            report(caster, skill.id(), failure);
            return CastResult.MODEL_UNAVAILABLE;
        }
        cast.point = point;
        if (permit != null || skill.targetsPlayersFromMob())
            effects.guard(cast.handle.id(), caster, permit, recipientPermit, skill.targetsPlayersFromMob());
        if (instant) trigger = cast;
        else {
            active.put(caster, cast);
            latest.putLast(caster, cast.handle);
            if (latest.size() > 4096) latest.pollFirstEntry();
        }
        dispatch.enter();
        try {
            return advance(cast, true);
        } finally {
            dispatch.leave();
        }
    }

    public long recoveryRemaining(UUID actor) { return cooldowns.remaining(actor, RECOVERY, now); }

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
            effects.pruneGuards((owner, id) -> {
                Cast cast = active.get(owner);
                return (cast == null || cast.handle.id() != id) && objects.countCast(owner, id) == 0
                        && zones.countCast(owner, id) == 0 && (flights == null || flights.countCast(owner, id) == 0)
                        && statuses.countCast(owner, id) == 0;
            });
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
            if (!warnings.isEmpty()) for (Cast cast : List.copyOf(warnings)) cast.refreshWarning();
            var due = schedule.get(now);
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

    public CastHandle lastCast(UUID owner) { return latest.get(owner); }

    public CastStatus status(CastHandle handle) {
        if (handle == null || !handle.belongsTo(identity) || dispatch.closed()) return null;
        UUID actor = handle.owner();
        long id = handle.id();
        return new CastStatus(handle, handle.phase, handle.result, objects.countCast(actor, id),
                zones.countCast(actor, id), flights == null ? 0 : flights.countCast(actor, id),
                effects.activeFx(actor, id), handle.releasedAt, handle.endedAt,
                statuses.countCast(actor, id) + motions.countCast(actor, id));
    }

    public boolean clearCast(CastHandle handle) {
        if (dispatch.closed() || dispatch.busy() || handle == null || !handle.belongsTo(identity)) return false;
        dispatch.enter();
        try {
            UUID actor = handle.owner();
            long id = handle.id();
            Cast cast = active.get(actor);
            boolean stopped = cast != null && cast.handle == handle && cancel(actor);
            int removed = objects.clearCast(actor, id) + zones.clearCast(actor, id)
                    + (flights == null ? 0 : flights.clearCast(actor, id)) + effects.stopFx(actor, id)
                    + statuses.clearSource(actor, id) + motions.clearSource(actor, id);
            return stopped || removed > 0;
        } finally { dispatch.leave(); }
    }

    public int retireSkills(Set<String> ids) {
        int removed = clearSkills(ids);
        cooldowns.retire(ids);
        var namespaces = new HashSet<String>();
        for (String id : ids) {
            int colon = id.indexOf(':');
            namespaces.add(colon < 0 ? "" : id.substring(0, colon));
        }
        owners.values().forEach(values -> values.keySet().removeAll(namespaces));
        owners.values().removeIf(Map::isEmpty);
        return removed;
    }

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

    public int resetEncounter(UUID owner) {
        Objects.requireNonNull(owner);
        if (dispatch.closed() || dispatch.busy()) return 0;
        cooldowns.forget(owner);
        owners.remove(owner);
        return clearOwned(owner);
    }

    public int clearOwned(UUID owner) {
        Objects.requireNonNull(owner);
        if (dispatch.closed() || dispatch.busy()) return 0;
        dispatch.enter();
        try {
            int stopped = cancel(owner) ? 1 : 0;
            return stopped + statuses.clearSource(owner, 0) + motions.clearSource(owner, 0)
                    + objects.clearOwned(owner) + zones.clearOwned(owner)
                    + (flights == null ? 0 : flights.clearOwned(owner)) + effects.stopFx(owner, 0);
        } finally { dispatch.leave(); }
    }

    public boolean interruptCast(CastHandle handle) {
        if (handle == null || !handle.belongsTo(identity) || dispatch.closed()
                || handle.phase != CastStatus.Phase.PREPARING) return false;
        Cast cast = active.get(handle.owner());
        return cast != null && cast.handle == handle && cast.due > 0 && !cast.released && interrupt(handle.owner());
    }

    public boolean interrupt(UUID caster) {
        if (notifying) return false;
        Cast cast = active.get(caster);
        if (cast == null || !cast.skill.interruptible() || cast.animation != null && cast.released) return false;
        cast.handle.phase = CastStatus.Phase.INTERRUPTED;
        finish(cast);
        return true;
    }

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

    public void detach(UUID actor) { removeActor(actor, false); }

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
        if (trigger != null) finish(trigger);
        for (Cast cast : List.copyOf(active.values())) finish(cast);
        schedule.clear();
        effects.pruneGuards((owner, id) -> true);
        cooldowns.clear();
        motions.close();
        objects.close();
        effects.stopFx(null, 0);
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
        if (cast == trigger || active.remove(cast.caster, cast)) {
            if (cast == trigger) trigger = null;
            if (cast.endTimeline!=null && cast.handle.phase!=CastStatus.Phase.ENDED) {
                try { cast.endTimeline.run(); }
                catch (RuntimeException error) { report(cast.caster,cast.skill.id(),error); }
            }
            cast.stopWarnings();
            cast.handle.endedAt = now;
            cast.claim.release();
            unschedule(cast);
            cast.dropCarried();
            cast.stopFx();
            if (cast.animation != null) {
                try { cast.animation.close(); }
                catch (RuntimeException error) { report(cast.caster, cast.skill.id(), error); }
            }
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
            if (!cast.checkModel(initial)) return CastResult.MODEL_UNAVAILABLE;
            if (cast.released && cast.animation != null && now >= cast.handle.startedAt() + cast.handle.endTick())
                return CastResult.ACCEPTED;
            if (!initial && (cast.released || cast.handle.hitTick() <= cast.handle.windupTicks()))
                cast.stopWarnings();
            if (!cast.released) {
                boolean windup = initial && cast.handle.windupTicks() > 0;
                var charge = cast.skill.charge();
                boolean preparing = windup || charge != null && cast.chargeStart < 0;
                if (!preparing) {
                    cast.dropCarried();
                    if (!cast.carrying() && cast.handle.hitTick() <= cast.handle.windupTicks()) cast.stopFx();
                }
                if (!cast.alive(cast.caster)) return CastResult.INVALID_CASTER;
                if (cast.skill.pointTarget()) {
                    if (cast.point == null) {
                        cast.point = world.pickGround(cast.caster, cast.skill.range()).orElse(null);
                        if (cast.point == null || !cast.running() || !world.pointActive(cast.caster, cast.point))
                            return CastResult.INVALID_TARGET;
                    } else {
                        // A new obstacle after aim lock must intercept the shot instead of cancelling it.
                        boolean locked = !initial && cast.skill.plan().shots > 0 && cast.animation != null;
                        boolean valid = locked ? world.pointActive(cast.caster, cast.point)
                                : world.canReachGround(cast.caster, cast.point, cast.skill.range());
                        if (!valid) return CastResult.INVALID_TARGET;
                    }
                } else if (cast.skill.aimTarget()) {
                    if (!cast.captureAim()) return CastResult.INVALID_TARGET;
                    if (cast.claim.needsDash) {
                        if (rooted(cast.caster)) return CastResult.CONTROLLED;
                        if (!motions.canDash(cast.caster, cast.aim.direction())) return CastResult.INVALID_TARGET;
                    }
                } else if (!cast.alive(cast.target)) return CastResult.INVALID_TARGET;
                if (cast.skill.target() == Skill.Target.MOB_PLAYER && (!cast.permitsRecipient(cast.target)
                        || !world.canTargetPlayer(cast.caster, cast.target, cast.skill.range()))) return CastResult.INVALID_TARGET;
                if (cast.skill.allyTarget()) {
                    if (!world.areas().allied(cast.caster, cast.caster)) return CastResult.PARTY_UNAVAILABLE;
                    if (!cast.canAssist()) return CastResult.INVALID_TARGET;
                } else if (cast.skill.target() == Skill.Target.ENEMY && (!cast.permitsRecipient(cast.target)
                        || !world.canTarget(cast.caster, cast.caster, cast.target, cast.skill.range())))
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
                if (!cast.authorized()) return CastResult.NOT_AUTHORIZED;
                Action operation = cast.skill.plan().objectAction;
                if (operation instanceof Action.Spawn spawn && spawn.spec().motion() != null) {
                    if (space == null) return CastResult.COMBAT_UNAVAILABLE;
                    cast.spawnCenter = space.position(cast.caster).orElse(null);
                    if (cast.spawnCenter == null || !cast.running()) return CastResult.INVALID_CASTER;
                }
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
                if (initial && cast.animation != null && !cast.animation.start())
                    return cast.modelError("Cannot start " + cast.handle.animation());
                if (initial && cast.carrying()) {
                    var shot = (Action.Projectile) cast.skill.release().getFirst();
                    var held = new Action.Fx(shot.flightFx().id(), Action.Fx.Anchor.CASTER, shot.flightFx().asset(), shot.locator());
                    cast.carried = world.startPreparationFx(held, cast.caster, cast.caster);
                    if (!cast.running()) { cast.dropCarried(); return CastResult.INVALID_CASTER; }
                }
                if (initial && preparing && cast.skill.preparation().fx() != null) {
                    cast.startFx();
                    if (!cast.running()) return CastResult.INVALID_CASTER;
                }
                if (initial) {
                    cast.admitted = cast != trigger;
                    String timeline=cast.skill.preparation().timeline();
                    if (timeline!=null) {
                        try { cast.endTimeline=world.startTimeline(timeline,cast.handle,cast.target); }
                        catch (RuntimeException error) { report(cast.caster,cast.skill.id(),error); }
                    }
                    publish(cast);
                    if (!cast.running()) return CastResult.ACCEPTED;
                }
                if (windup) {
                    cast.scheduleAfter(cast.handle.windupTicks());
                    if (cast.skill.release().size() == 1 && cast.skill.release().getFirst() instanceof Action.Area area
                            && area.target() == AreaTarget.MOB_PLAYERS) {
                        warnings.add(cast);
                        cast.warn(area.shape(), Math.max(cast.handle.windupTicks(), cast.handle.hitTick()));
                    }
                    return CastResult.ACCEPTED;
                }
                if (charge != null) {
                    if (cast.chargeStart < 0) {
                        cast.chargeStart = now;
                        cast.scheduleAfter(charge.maxTicks());
                        return CastResult.ACCEPTED;
                    }
                    cast.tier = charge.tier(now - cast.chargeStart);
                    cast.power = new Power(cast.power.level(), cast.tier.scale(), cast.power.variables(), cast.handle.id());
                }
                if (staged != null) cast.power.variables().commitWritesFrom(staged);
                objectWork += work;
                if (cast.tier != null && cast.tier.timeline() != null) {
                    try { world.startTimeline(cast.tier.timeline(), cast.handle, cast.target); }
                    catch (RuntimeException error) { report(cast.caster,cast.skill.id(),error); }
                }
                cast.released = true;
                cast.handle.phase = CastStatus.Phase.RELEASED;
                cast.handle.releasedAt = now;
                releases++;
                if (cast != trigger) cooldowns.start(cast.caster, RECOVERY, now, cast.animation == null
                        ? cast.skill.recoveryTicks() : cast.handle.endTick() - cast.handle.windupTicks());
                cooldowns.start(cast.caster, cast.skill.id(), now, cast.skill.cooldownTicks());
                publish(cast);
                if (!cast.running()) return CastResult.ACCEPTED;
                if (cast.handle.hitTick() > cast.handle.windupTicks()) {
                    cast.scheduleAfter(cast.handle.hitTick() - cast.handle.windupTicks());
                    return CastResult.ACCEPTED;
                }
            } else if (cast.skill.aimTarget() && !cast.captureAim()) {
                return CastResult.ACCEPTED;
            }
            if (cast.animation != null && (!cast.authorized() || !cast.alive(cast.caster))) return CastResult.NOT_AUTHORIZED;
            if (cast.animation != null && cast.handle.hitTick() >= 0) cast.stopFx();
            cast.execute();
            if (cast.animation != null && cast.running() && !cast.failed) {
                cast.scheduleAfter(Math.toIntExact(cast.handle.startedAt() + cast.handle.endTick() - now));
            }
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
        }
    }

    private final class Cast implements EffectExecutor.Source {
        final UUID caster;
        final UUID target;
        final Skill skill;
        final CastHandle handle;
        final CombatAnimation animation;
        final Map<String, Vec3> sockets;
        final Map<String, Set<UUID>> hitGroups = new HashMap<>();
        boolean admitted;
        boolean failed;
        final Reservations.Claim claim;
        final BooleanSupplier permit;
        final Predicate<UUID> recipientPermit;
        long due;
        boolean released;
        Charge.Tier tier;
        long chargeStart = -1;
        UUID preparationFx;
        UUID carried;

        Runnable endTimeline;
        boolean carrying() {
            return skill.release().getFirst() instanceof Action.Projectile shot && shot.carry();
        }

        void dropCarried() {
            if (carried == null) return;
            UUID instance = carried;
            carried = null;
            try { world.stopPreparationFx(instance); }
            catch (RuntimeException error) { report(caster, skill.id(), error); }
        }
        Power power;
        Aim aim;
        GroundPoint point;
        Vec3 spawnCenter;
        int index;
        int iteration;
        Set<UUID> excluded;
        UUID previous;

        Cast(UUID caster, UUID target, Skill skill, Reservations.Claim claim, int level, BooleanSupplier permit,
             Predicate<UUID> recipientPermit) {
            var prep = skill.preparation();
            String clip = prep.animation();
            if (clip == null) {
                animation = null;
                handle = new CastHandle(identity, caster, skill.id(), now, skill.windupTicks());
            } else {
                animation = world.combatAnimation(caster, clip);
                if (animation == null) throw new IllegalStateException("No attached model or combat clip " + clip);
                int release = animation.releaseTick(), hit = animation.hitTick(), end = animation.endTick();
                boolean volley = skill.plan().shots > 0;
                if (release < 1 || end <= release || end > 12000
                        || (volley ? hit != -1 : hit < release || hit >= end)) {
                    animation.close();
                    throw new IllegalStateException("Invalid release/hit/end markers for " + clip
                            + (volley ? " (projectiles use collision, omit hit)" : " (hit required)"));
                }
                handle = new CastHandle(identity, caster, skill.id(), now, release, clip, hit, end);
            }
            sockets = skill.plan().locators.isEmpty() ? Map.of() : new HashMap<>();
            this.permit = permit;
            this.recipientPermit = recipientPermit;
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

        CastResult modelError(String message) {
            report(caster, skill.id(), new IllegalStateException(message));
            return CastResult.MODEL_UNAVAILABLE;
        }

        boolean checkModel(boolean initial) {
            try {
                if (!initial && animation != null && !animation.active())
                    throw new IllegalStateException("Animation detached: " + handle.animation());
                var fx = skill.preparation().fx();
                if (fx != null && fx.locator() != null)
                    socket(fx.locator());
                for (String name : skill.plan().locators) sockets.put(name, socket(name));
                return true;
            } catch (RuntimeException error) {
                report(caster, skill.id(), error);
                return false;
            }
        }

        Vec3 socket(String name) {
            return world.locator(caster, name).orElseThrow(() ->
                    new IllegalStateException("Missing model or locator: " + name));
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
            return trigger == this || active.get(caster) == this;
        }

        boolean alive(UUID actor) {
            return running() && world.active(actor) && running() && dispatch.current(actor);
        }

        void scheduleAfter(int ticks) {
            due = now + ticks;
            schedule.computeIfAbsent(due, ignored -> new LinkedHashSet<>()).add(this);
            pending++;
        }

        @Override public boolean permitsRecipient(UUID victim) {
            try {
                return running() && (!skill.targetsPlayersFromMob() || authorized()) && recipientPermit.test(victim) && running();
            } catch (RuntimeException | LinkageError failure) {
                return false;
            }
        }

        boolean authorized() {
            try {
                return (permit == null || permit.getAsBoolean()) && running();
            } catch (RuntimeException | LinkageError failure) {
                if (failure instanceof RuntimeException error) report(caster, skill.id(), error);
                return false;
            }
        }

        void refreshWarning() {
            long until = handle.hitTick() < 0 ? due : handle.startedAt() + handle.hitTick();
            if (!running() || until <= now || (until - now) % 3 != 0) return;
            if (authorized()) {
                if (visuals != null) for (var visual : visuals) refresh(visual);
            } else if (running()) {
                handle.result = CastResult.NOT_AUTHORIZED;
                handle.phase = CastStatus.Phase.FAILED;
                finish(this);
            }
        }

        List<CombatWorld.AreaVisual> visuals;

        void warn(AreaShape shape, int duration) {
            try {
                var visual = world.warning(caster, point, aim, shape, duration);
                if (visual == null) return;
                if (!running()) { visual.close(); return; }
                if (visuals == null) visuals = new ArrayList<>();
                visuals.add(visual);
                refresh(visual);
            } catch (RuntimeException error) {
                report(caster, skill.id(), error);
            }
        }

        void refresh(CombatWorld.AreaVisual visual) {
            try { visual.refresh(); }
            catch (RuntimeException error) { report(caster, skill.id(), error); }
        }

        void stopWarnings() {
            warnings.remove(this);
            var open = visuals;
            visuals = null;
            if (open == null) return;
            for (var visual : open) {
                try { visual.close(); }
                catch (RuntimeException error) { report(caster, skill.id(), error); }
            }
        }

        // Timeline actions are flattened to delays. A repeated telegraph lasts until its next pulse.
        int warningDuration() {
            var actions = skill.release();
            if (actions.get(index) instanceof Action.Repeat repeat && iteration + 1 < repeat.count())
                return repeat.intervalTicks();
            for (int i = index + 1; i < actions.size(); i++) {
                if (actions.get(i) instanceof Action.Delay delay) return delay.ticks();
                if (actions.get(i) instanceof Action.Area) break;
            }
            return 1;
        }

        boolean warned;

        boolean captureAim() {
            if (aim != null && (animation != null || skill.targetsPlayersFromMob() || warned)) return running();
            aim = world.aim(caster).orElse(null);
            return aim != null && running() && (!skill.targetsPlayersFromMob()
                    || Math.hypot(aim.direction().x(), aim.direction().z()) > 1e-8);
        }

        boolean canAssist() {
            return world.canAssist(caster, target, skill.range()) && running();
        }

        void execute() {
            while (index < skill.release().size() && alive(caster) && (skill.needsNoEntity() || alive(target))) {
                if (skill.targetsPlayersFromMob() && !authorized()) { failed = true; return; }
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
                            zones.createAt(caster, point, skill.id(), spec, zoneEffects(caster, power.snapshot(), spec.target(), point), handle.id());
                        else zones.create(caster, target, skill.id(), spec, zoneEffects(caster, power.snapshot(), spec.target(), null), handle.id());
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
            boolean directed = skill.target() == Skill.Target.MOB_PLAYER;
            if (skill.targetsPlayersFromMob() && !authorized()) return false;
            if (directed && (!permitsRecipient(current) || !world.canTargetPlayer(caster, current, skill.range()))) return false;
            if (action instanceof Action.Area area) select(caster, target, aim, point, area, skill.id(), this, power);
            else if (action instanceof Action.Telegraph warning) {
                warned = true;
                warn(warning.shape(), warningDuration());
            } else if (action instanceof Action.Projectile shot) {
                launch(this, current, shot, directed || shot.mobPlayers());
            } else if (aim != null && action instanceof Action.Motion move) {
                if (rooted(caster) || !motions.startDash(caster, aim.direction(), move.spec(), skill.id(), handle.id())) return false;
            } else {
                effects.batch(caster, from, current, skill.id(), this, power,
                        directed ? AreaTarget.MOB_PLAYERS : skill.allyTarget() ? AreaTarget.ALLIES : null, point).apply(action);
            }
            return alive(caster) && (skill.needsNoEntity() || alive(current));
        }
    }

    private void select(UUID caster, UUID target, Aim aim, GroundPoint point, Action.Area area, String skillId,
                        EffectExecutor.Source source, Power power) {
        UUID center = point != null || area.atCaster() ? caster : target;
        var shape = source instanceof Cast cast && cast.tier != null ? cast.tier.shape(area.shape()) : area.shape();
        var query = new AreaQuery.Search(caster, center, target, aim, point, shape, area.limit(), area.sight(),
                area.target(), area.selection().sort(), actor -> source.running() && (caster.equals(actor) || source.permitsRecipient(actor))
                        && effects.matches(power, caster, actor, area.selection().where()));
        var victims = world.areas().select(query);
        if (source.running()) {
            try { world.areaImpact(caster, center, target, point, aim, shape == area.shape() ? area :
                    new Action.Area(shape,area.anchor(),area.limit(),area.sight(),area.effects(),area.target(),area.selection())); }
            catch (RuntimeException error) { report(caster, skillId, error); }
        }
        for (var victim : victims) {
            if (!source.running() || !world.active(caster) || !dispatch.current(caster)) return;
            if (!world.active(victim) || !dispatch.current(victim)) continue;
            if (area.target() == AreaTarget.MOB_PLAYERS && !source.permitsRecipient(victim)) continue;
            effects.batch(caster, center, victim, skillId, source, power, area.target(), point).run(area.effects());
        }
    }

    private ZoneEngine.Listener zoneEffects(UUID owner, Power power, AreaTarget selection, GroundPoint point) {
        return new ZoneEngine.Listener() {
            @Override public boolean matches(UUID caster, UUID target, Condition where) {
                return effects.matches(power, caster, target, where);
            }

            @Override public boolean authorized() {
                return selection != AreaTarget.MOB_PLAYERS || effects.authorized(power.castId());
            }

            @Override public boolean permits(UUID target) {
                return selection == AreaTarget.MOB_PLAYERS ? effects.permitsRecipient(power.castId(), target)
                        : effects.allowed(power.castId(), owner, target);
            }

            @Override public void effects(long zoneId, UUID caster, UUID target, UUID center, String skillId, List<Action> actions) {
                member(zoneId, caster, target, center, skillId, actions, 0);
            }

            @Override public void member(long zoneId, UUID caster, UUID target, UUID center, String skillId, List<Action> actions, int count) {
                if (!zones.current(zoneId)) return;
                var source = new EffectExecutor.Source() {
                    public boolean running() { return zones.current(zoneId); }
                    public boolean permitsHealing() { return true; }
                    public boolean permitsRecipient(UUID victim) { return permits(victim); }
                };
                var snapshot = count == 0 || power.variables() == null ? power
                        : new Power(power.level(), power.scale(), power.variables().resolving(count), power.castId());
                effects.batch(caster, center, target, skillId, source, snapshot, selection, point).run(actions);
            }
        };
    }

    private void launch(Cast cast, UUID primary, Action.Projectile shot, boolean players) {
        if (flights == null) throw new IllegalStateException("Missing projectile world");
        UUID owner = cast.caster;
        String skillId = cast.skill.id();
        Aim aim = cast.aim;
        GroundPoint point = cast.point;
        Vec3 origin = aim != null ? aim.origin() : space.position(owner).orElse(null);
        if (origin == null) return;
        if (shot.locator() != null) {
            // A scaled or animated socket must not launch the shot through nearby cover.
            Vec3 socket = cast.sockets.get(shot.locator());
            if (socket.subtract(origin).length() <= 8
                    && !space.obstructed(owner, origin, socket, shot.spec().radius())) origin = socket;
        }
        Vec3 destination = null;
        Vec3 direction;
        if (aim != null) direction = aim.offset(shot.yaw(), shot.pitch());
        else {
            destination = point == null ? space.position(primary).orElse(null)
                    : point.position().add(new Vec3(0, shot.aimHeight(), 0));
            if (destination == null || destination.equals(origin)) {
                if (shot.carry()) cast.stopFx();
                return;
            }
            direction = destination.subtract(origin);
            if (point != null) direction = new Aim(origin, direction).offset(shot.yaw(), shot.pitch());
        }
        Power power = cast.power.snapshot();
        var shared = shot.hitGroup() == null ? null : cast.hitGroups.computeIfAbsent(shot.hitGroup(), k -> new HashSet<>());
        cast.claim.launch();
        int count = shot.reservedZones();
        var allocation = count == 0 ? null : cast.claim.reserveImpact(count);
        // A carried warning belongs to the flight, which can outlive recovery.
        UUID warning = shot.carry() ? cast.preparationFx : null;
        if (shot.carry()) cast.preparationFx = null;
        class Cleanup implements Runnable {
            UUID visual;
            public void run() {
                if (allocation != null) allocation.release();
                if (warning != null) {
                    try { world.stopPreparationFx(warning); }
                    catch (RuntimeException error) { report(owner, skillId, error); }
                }
                if (visual != null) {
                    try { world.stopPreparationFx(visual); }
                    catch (RuntimeException error) { report(owner, skillId, error); }
                }
            }
        }
        var cleanup = new Cleanup();
        long id;
        try {
            id = flights.launch(owner, primary, origin, direction, shot.spec(),
                    (source, victim, position, current) -> {
                        if (victim != null && shared != null && !shared.add(victim)) return;
                        impact(owner, source, victim, position, current, skillId, shot, power, players, allocation);
                    }, power.castId(), skillId,
                    players ? () -> effects.authorized(power.castId()) : null,
                    players ? victim -> effects.permitsRecipient(power.castId(), victim) : null, cleanup);
        } catch (RuntimeException failure) {
            cleanup.run();
            throw failure;
        }
        if (shot.spec().arcHeight() > 0) flights.arc(id, destination);
        if (shot.flightFx() != null) {
            try { cleanup.visual = world.flightFx(shot.flightFx(), owner, () -> flights.state(id).orElse(null)); }
            catch (RuntimeException error) { report(owner, skillId, error); }
        }
    }

    private void impact(UUID owner, UUID source, UUID victim, Vec3 position, BooleanSupplier current,
                        String skillId, Action.Projectile shot, Power original, boolean players, Reservations.Claim allocation) {
        boolean reflected = !source.equals(owner);
        Power power = reflected ? new Power(original.level(), original.scale(), original.variables()) : original;
        var selection = players && !reflected ? AreaTarget.MOB_PLAYERS : null;
        var contact = new EffectExecutor.Source() {
            public boolean running() {
                return current.getAsBoolean() && (selection == null || effects.authorized(power.castId()));
            }
            public boolean permitsHealing() { return true; }
            public boolean permitsRecipient(UUID target) {
                return selection == null ? effects.allowed(power.castId(), source, target)
                        : effects.permitsRecipient(power.castId(), target);
            }
        };
        GroundPoint point = null;
        var immediate = effects.batch(source, source, victim, skillId, contact, power, selection, null);
        for (var action : shot.onHit()) {
            if (!contact.running() || !world.active(source) || !dispatch.current(source)) return;
            if (action instanceof Action.Area || action instanceof Action.Zone
                    || action instanceof Action.Fx fx && fx.at() == Action.Fx.Anchor.POINT) {
                if (reflected || victim != null && !contact.permitsRecipient(victim) || !contact.running()) continue;
                if (point == null) point = world.impactPoint(source, position).orElse(null);
                if (point == null || !world.pointActive(source, point) || !contact.running()) continue;
                if (action instanceof Action.Fx fx)
                    effects.batch(source, source, victim, skillId, contact, power, selection, point).show(fx);
                else if (action instanceof Action.Area area) select(source, victim, null, point, area, skillId, contact, power);
                else {
                    var spec = ((Action.Zone) action).spec();
                    allocation.createZone();
                    zones.createAt(source, point, skillId, spec, zoneEffects(source, power, spec.target(), point), power.castId());
                }
            } else if (dispatch.current(victim) && world.active(victim)) immediate.apply(action);
        }
    }
}
