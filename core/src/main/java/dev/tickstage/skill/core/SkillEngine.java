package dev.tickstage.skill.core;

import dev.tickstage.skill.core.combat.Attributes;
import dev.tickstage.skill.core.combat.DamagePipeline;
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
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Single-threaded simulation. The host drives time one tick at a time.
 * Each caster owns at most one cast, with at most one scheduled continuation.
 */
public final class SkillEngine implements AutoCloseable {
    /** Shared by ordinary casts. Detached effects retain just the two release parameters. */
    private record Power(int level, double scale) {
        static final Power BASE = new Power(1, 1);
    }

    private final CombatWorld world;
    private final Reservations reservations;
    private final Attributes attributes;
    private final Formula.Context values;
    private final DamagePipeline damage;
    private final ResourcePort resources;
    private final ProjectileWorld space;
    private final ProjectileEngine flights;
    private final ZoneEngine zones;
    private final MotionEngine motions;
    private final ControlState controls = new ControlState();
    private final StatusEngine statuses = new StatusEngine(new StatusEffects());
    private final Map<UUID, Cast> active = new HashMap<>();
    private final Map<Long, LinkedHashSet<Cast>> schedule = new HashMap<>();
    // Empty id is reserved. A valid skill id is never empty.
    private static final String RECOVERY = "";
    private final Cooldowns cooldowns = new Cooldowns();
    private long now;
    private int pending;
    private boolean closed;
    private final CombatDispatch dispatch = new CombatDispatch();

    public SkillEngine(CombatWorld world) {
        this(world, new ResourcePool(Map.of()));
    }

    public SkillEngine(CombatWorld world, ResourcePort resources) {
        this(world, resources, CombatLimits.DEFAULT);
    }

    public SkillEngine(CombatWorld world, ResourcePort resources, CombatLimits limits) {
        reservations = new Reservations(limits);
        this.resources = Objects.requireNonNull(resources);
        this.world = Objects.requireNonNull(world);
        attributes = new Attributes(world::attribute);
        values = new Formula.Context() {
            @Override public double get(UUID actor, String key) { return attributes.get(actor, key); }
            @Override public double resource(UUID actor, String id) { return balance(actor, id); }
            @Override public int stacks(UUID source, UUID target, String id) {
                return statuses.stacks(source, target, id);
            }
        };
        damage = Objects.requireNonNull(world.damagePipeline(attributes));
        motions = new MotionEngine(world.motionWorld());
        zones = new ZoneEngine(world, zoneEffects(Power.BASE, AreaTarget.ENEMIES, null));
        space = world.projectileWorld();
        flights = space == null ? null : new ProjectileEngine(space, this::projectileContact);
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
    public int activeZones() { return zones.size(); }

    public boolean hasZone(UUID actor, String key) { return zones.has(actor, key); }

    /** Explicit host control. Detonation callbacks cannot recursively end another zone. */
    public boolean endZone(UUID actor, String key, boolean expire) {
        if (closed || dispatch.busy()) return false;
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
    public long capacityRejections() { return reservations.rejected(); }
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
        return begin(caster, target, null, skill, level);
    }

    /** Cast at a specific surface without rotating the caster. The host still verifies reachability. */
    public CastResult castAt(UUID caster, GroundPoint point, Skill skill, int level) {
        if (closed) return CastResult.CLOSED;
        if (point == null || !skill.pointTarget()) return CastResult.INVALID_TARGET;
        return begin(caster, null, point, skill, level);
    }

    private CastResult begin(UUID caster, UUID target, GroundPoint point, Skill skill, int level) {
        if (closed) return CastResult.CLOSED;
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
        Cast cast = new Cast(caster, target, skill, claim, level);
        cast.point = point;
        active.put(caster, cast);
        dispatch.enter();
        try {
            return advance(cast, true);
        } finally {
            dispatch.leave();
        }
    }

    public long recoveryRemaining(UUID actor) { return cooldowns.remaining(actor, RECOVERY, now); }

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
        if (closed) return CastResult.CLOSED;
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
        if (closed || dispatch.busy()) return;
        dispatch.enter();
        try {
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
            if (flights != null) flights.tick();
            var due = schedule.get(now);
            // A callback can remove other entries, including all remaining work.
            while (!closed && due != null && !due.isEmpty()) {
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

    public boolean interrupt(UUID caster) {
        Cast cast = active.get(caster);
        if (cast == null || !cast.skill.interruptible()) return false;
        finish(cast);
        return true;
    }

    /** Force cancellation even for uninterruptible casts. Retains cooldowns. */
    public void cancel(UUID actor) {
        Cast cast = active.get(actor);
        if (cast != null) finish(cast);
    }

    /** Death, disconnect or world change invalidates effects but must not reset cooldowns. */
    public void detach(UUID actor) { removeActor(actor, false); }

    /** Permanently discard a combatant, including its cooldowns and resource account. */
    public void forget(UUID actor) { removeActor(actor, true); }

    private void removeActor(UUID actor, boolean permanent) {
        dispatch.enter();
        try {
            dispatch.detach(actor);
            cancel(actor);
            motions.forget(actor);
            statuses.forget(actor);
            zones.forget(actor);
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
        if (closed) return;
        closed = true;
        // Stopping a visual may dispatch a synchronous host callback.
        for (Cast cast : List.copyOf(active.values())) finish(cast);
        schedule.clear();
        cooldowns.clear();
        motions.close();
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
            cast.claim.release();
            unschedule(cast);
            cast.stopFx();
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
                    if (!world.combatAvailable(cast.skill) || !cast.running()) return CastResult.COMBAT_UNAVAILABLE;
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
                boolean needsParty = cast.claim.needsParty;
                if (cast.skill.release().getFirst() instanceof Action.EndZone end) {
                    if (!zones.has(cast.caster, end.key())) return CastResult.NO_ZONE;
                    needsParty |= end.expire() && zones.friendly(cast.caster, end.key());
                }
                if (needsParty && (!world.areas().allied(cast.caster, cast.caster) || !cast.running()))
                    return CastResult.PARTY_UNAVAILABLE;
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
                    cast.power = new Power(cast.power.level, charge.scale(now - cast.chargeStart));
                }
                cast.released = true;
                cooldowns.start(cast.caster, RECOVERY, now, cast.skill.recoveryTicks());
                cooldowns.start(cast.caster, cast.skill.id(), now, cast.skill.cooldownTicks());
            } else if (cast.skill.aimTarget() && !cast.captureAim()) {
                // A released volley never reuses a stale pose if the actor becomes unavailable.
                return CastResult.ACCEPTED;
            }
            cast.execute();
            return CastResult.ACCEPTED;
        } catch (RuntimeException error) {
            report(cast.caster, cast.skill.id(), error);
            return cast.released ? CastResult.ACCEPTED : CastResult.INVALID_TARGET;
        } finally {
            if (cast.due == 0) finish(cast);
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
            UUID owner = status.source(), target = status.target();
            String id = status.definition().id();
            if (!world.active(owner) || !world.active(target)) {
                statuses.remove(owner, target, id);
                return;
            }
            double amount = effect.amount().evaluateWith(values, owner, target);
            if (periodic) amount *= status.stacks();
            if (amount > 0 && statuses.current(status))
                damage.apply(new DamageRequest(owner, target, id, amount, effect.type()));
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

    private final class Cast {
        final UUID caster;
        final UUID target;
        final Skill skill;
        final Reservations.Claim claim;
        long due;
        boolean released;
        long chargeStart = -1;
        UUID preparationFx;
        Power power;
        Aim aim;
        GroundPoint point;
        int index;
        int iteration;
        Set<UUID> excluded;
        UUID previous;

        Cast(UUID caster, UUID target, Skill skill, Reservations.Claim claim, int level) {
            this.power = level == 1 ? Power.BASE : new Power(level, 1);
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

        boolean running() {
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
                    case Action.EndZone end -> zones.end(caster, end.key(), end.expire());
                    case Action.Zone zone -> {
                        claim.createZone();
                        var spec = zone.spec();
                        if (point != null)
                            zones.createAt(caster, point, skill.id(), spec, zoneEffects(power, spec.target(), point));
                        else if (power == Power.BASE && spec.target() == AreaTarget.ENEMIES)
                            zones.create(caster, target, skill.id(), spec);
                        else zones.create(caster, target, skill.id(), spec, zoneEffects(power, spec.target(), null));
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
                            for (var effect : area.effects()) {
                                immediate(effect, caster, center, victim, skill.id(), this, power, area.target(), point);
                                if (!alive(victim) || !alive(caster)) break;
                            }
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
                launch(caster, current, skill.id(), shot, power, aim);
            } else if (aim != null && action instanceof Action.Motion move) {
                if (rooted(caster) || !motions.startDash(caster, aim.direction(), move.spec())) return false;
            } else {
                immediate(action, caster, from, current, skill.id(), this, power,
                        skill.allyTarget() ? AreaTarget.ALLIES : null, point);
            }
            return alive(caster) && (skill.needsNoEntity() || alive(current));
        }
    }

    // Capture release power without retaining a completed Cast or its scheduled actions.
    private ZoneEngine.Listener zoneEffects(Power power, AreaTarget selection, GroundPoint point) {
        return (zoneId, caster, target, center, skillId, effects) -> {
            for (var effect : effects) {
                if (!zones.current(zoneId) || !world.active(caster) || !world.active(target)
                        || !dispatch.current(caster, center, target)) break;
                immediate(effect, caster, center, target, skillId, null, power, selection, point);
            }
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
        flights.launch(owner, primary, origin, direction, shot.spec(), (source, victim) -> {
            for (var effect : shot.onHit()) {
                if (closed || !world.active(source) || !world.active(victim) || !dispatch.current(source, source, victim)) break;
                immediate(effect, source, source, victim, skillId, null, power, null, null);
            }
        });
    }

    private boolean valid(Cast parent, UUID caster, UUID from, UUID target) {
        return !closed && (parent == null || parent.running()) && dispatch.current(caster, from, target);
    }

    private void immediate(Action action, UUID caster, UUID from, UUID target, String id, Cast parent,
                           Power power, AreaTarget selection, GroundPoint point) {
        boolean friendly = selection == AreaTarget.ALLIES || selection == AreaTarget.PARTY;
        if (friendly && !selection.permits(world.areas(), caster, target)) return;
        if (!valid(parent, caster, from, target)) return;
        switch (action) {
            case Action.Branch branch -> {
                boolean taken = branch.condition().test(values, caster, target, power.level);
                for (Action effect : taken ? branch.thenActions() : branch.elseActions()) {
                    if (closed || !world.active(caster) || !world.active(target)) break;
                    if (!valid(parent, caster, from, target)) break;
                    immediate(effect, caster, from, target, id, parent, power, selection, point);
                }
            }
            case Action.Damage hit -> {
                double amount = hit.amount().evaluateWith(values, caster, target, power.level) * power.scale;
                if (amount <= 0 || closed || !world.active(caster) || !world.active(target)) return;
                if (!valid(parent, caster, from, target)) return;
                var result = damage.apply(new DamageRequest(caster, target, id, amount, hit.type()));
                if (result.outcome() != DamageResult.Outcome.APPLIED || result.healthLost() <= 0) return;
                if (closed || !world.active(caster) || parent != null && !parent.running()) return;
                if (hit.lifeSteal() > 0) world.heal(caster, caster, result.healthLost() * hit.lifeSteal());
                for (var effect : hit.onDamage()) {
                    if (closed || !world.active(caster) || !world.active(target)) break;
                    if (!valid(parent, caster, from, target)) break;
                    immediate(effect, caster, from, target, id, parent, power, selection, point);
                }
            }
            case Action.Extension actionExtension -> {
                try {
                    var signature = actionExtension.signature();
                    if (!world.extensionAvailable(signature)) return;
                    Map<String, Double> args = actionExtension.args().isEmpty() ? Map.of() : new HashMap<>();
                    for (var arg : actionExtension.args().entrySet()) {
                        if (!valid(parent, caster, from, target)) return;
                        args.put(arg.getKey(), arg.getValue().number(values, caster, target, power.level));
                    }
                    if (!world.active(caster) || !world.active(target) || !valid(parent, caster, from, target)) return;
                    world.extension(new ExtensionCall(signature, caster, from, target, id, now, power.level,
                            power.scale, args, actionExtension.options(), point));
                } catch (RuntimeException error) {
                    report(caster, id, error);
                }
            }
            case Action.Heal heal -> {
                double amount = heal.amount().evaluateWith(values, caster, target, power.level) * power.scale;
                if (amount > 0 && !closed && (parent == null || parent.running())
                        && (!friendly || selection.permits(world.areas(), caster, target))
                        && (parent == null || !parent.skill.allyTarget() || parent.canAssist())
                        && valid(parent, caster, from, target))
                    world.heal(caster, heal.self() ? caster : target, amount);
            }
            case Action.Motion move -> {
                UUID mover = move.spec().kind() == MotionSpec.Kind.DASH ? caster : target;
                if (!rooted(mover)) motions.start(caster, target, move.spec());
            }
            case Action.Resource resource -> resources.add(resource.self() ? caster : target,
                    resource.id(), resource.delta(), now);
            case Action.Status s -> statuses.apply(caster, s.self() ? caster : target, s.definition(), s.stacks());
            case Action.RemoveStatus s -> statuses.remove(caster, s.self() ? caster : target, s.id());
            case Action.Fx fx -> {
                try {
                    if (point != null && (fx.at() == Action.Fx.Anchor.POINT
                            || fx.at() == Action.Fx.Anchor.ORIGIN && target != null)) {
                        world.pointFx(fx, caster, point, false);
                        return;
                    }
                    UUID anchor = switch (fx.at()) {
                        case CASTER -> caster;
                        case TARGET -> target;
                        case ORIGIN -> from;
                        case POINT -> throw new IllegalStateException("Point FX requires a ground anchor");
                    };
                    world.fx(fx, from, anchor);
                } catch (RuntimeException error) {
                    report(caster, id, error);
                }
            }
            default -> throw new IllegalArgumentException("Unsupported effect: " + action);
        }
    }
}
