package dev.tickstage.skill.core;

import dev.tickstage.skill.core.geometry.AreaShape;
import dev.tickstage.skill.core.geometry.AreaAnchor;
import dev.tickstage.skill.core.geometry.AreaTarget;
import dev.tickstage.skill.core.motion.MotionSpec;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

public record Skill(String id, String name, double range, Preparation preparation, int cooldownTicks,
                    List<Action> release, Map<String, Double> cost, Target target, int recoveryTicks, int maxLevel) {
    public enum Target { SELF, ENEMY, MOB_PLAYER, ALLY, AIM, POINT }

    public boolean targetsPlayersFromMob() {
        return target == Target.MOB_PLAYER || plan().mobPlayers;
    }

    public boolean pointTarget() { return target == Target.POINT; }
    public boolean needsNoEntity() { return aimTarget() || pointTarget(); }

    public boolean aimTarget() { return target == Target.AIM; }
    public boolean selfTarget() { return target == Target.SELF; }
    public boolean allyTarget() { return target == Target.ALLY; }

    public record Preparation(int windupTicks, boolean interruptible, Charge charge, Action.Fx fx, String animation, String timeline, SkillContext context) {
        public Preparation(int windupTicks, boolean interruptible, Charge charge, Action.Fx fx, String animation, String timeline) {
            this(windupTicks, interruptible, charge, fx, animation, timeline, null);
        }
        public Preparation(int windupTicks, boolean interruptible, Charge charge, Action.Fx fx,String animation) {
            this(windupTicks, interruptible, charge, fx, animation, null);
        }

        public Preparation(int windupTicks, boolean interruptible, Charge charge, Action.Fx fx) {
            this(windupTicks, interruptible, charge, fx, null);
        }

        public Preparation {
            if (timeline!=null && !timeline.matches("[a-zA-Z_][a-zA-Z0-9_.-]{0,47}"))
                throw new IllegalArgumentException("Invalid timeline");
            if (animation != null) {
                checkSocket(animation);
                if (windupTicks != 0 || charge != null)
                    throw new IllegalArgumentException("Animation determines the windup and cannot charge");
            }
            checkTicks(windupTicks, 0);
            if (fx != null && windupTicks == 0 && charge == null && animation == null)
                throw new IllegalArgumentException("Preparation FX requires windup or charge");
        }
    }

    public int windupTicks() { return preparation.windupTicks(); }
    public boolean interruptible() { return preparation.interruptible(); }
    public Charge charge() { return preparation.charge(); }

    private static final Pattern ID = Pattern.compile("[a-z][a-z0-9_.-]*(?::[a-z][a-z0-9_.-]*)?");

    public Skill {
        checkId(id);
        Formula.checkLevel(maxLevel);
        if (name.isBlank() || name.length() > 128) throw new IllegalArgumentException("Invalid name");
        checkRange(range);
        java.util.Objects.requireNonNull(preparation);
        checkTicks(cooldownTicks, 0);
        checkTicks(recoveryTicks, 0);
        cost = Map.copyOf(cost);
        if (cost.size() > 16) throw new IllegalArgumentException("At most 16 resource costs");
        cost.forEach((resource, amount) -> {
            checkId(resource);
            if (!Double.isFinite(amount) || amount < 0) throw new IllegalArgumentException("Invalid cost");
        });
        release = new ReleasePlan(release, cost.keySet());
        for (Action action : release) {
            if (action instanceof Action.Projectile p && p.carry()
                    && (preparation.animation() == null || release.size() != 1 || target != Target.POINT))
                throw new IllegalArgumentException("carry requires one animated point projectile");
        }
        if (preparation.animation() != null) {
            if (recoveryTicks != 0 || release.stream().anyMatch(a -> a instanceof Action.Delay
                    || a instanceof Action.Repeat || a instanceof Action.Chain))
                throw new IllegalArgumentException("Animated casts use clip markers instead of recovery, delay, repeat or chain");
            if (((ReleasePlan) release).shots > 0 && release.stream().anyMatch(a ->
                    !(a instanceof Action.Projectile || a instanceof Action.Fx)))
                throw new IllegalArgumentException("Animated volleys may only launch projectiles and FX");
        }
        java.util.Objects.requireNonNull(target);
        checkPoint(target, preparation.fx(), release);
        checkSelection(target, release);
        if (target == Target.AIM) {
            if (preparation.fx() != null && preparation.fx().at() == Action.Fx.Anchor.TARGET)
                throw new IllegalArgumentException("Aimed preparation FX requires caster or origin");
            if (!checkAim(release)) throw new IllegalArgumentException("An aimed skill must launch a projectile, select an area or dash");
        }
        if (target == Target.ENEMY || target == Target.MOB_PLAYER) checkOffsets(release);
        if (target == Target.SELF) checkSelf(release);
        if (target == Target.ALLY) checkAlly(release);
    }

    public List<ExtensionSignature> extensions() { return plan().extensions; }

    public Set<String> requiredAttributes(boolean builtinDamage) {
        return builtinDamage ? plan().builtinAttributes : plan().explicitAttributes;
    }

    public Set<String> casterResources() { return plan().casterResources; }

    public Set<String> referencedResources() { return plan().resources; }

    public boolean usesOwnerVariables() { return plan().owner; }

    ReleasePlan plan() { return (ReleasePlan) release; }

    public static void checkRelease(List<Action> release) {
        inspect(release);
    }

    static ReleasePlan.Dependencies inspect(List<Action> release) {
        if (release.isEmpty() || release.size() > 64) throw new IllegalArgumentException("Expected 1..64 actions");
        var dependencies = new ReleasePlan.Dependencies();
        steps(release, 0, dependencies);
        return dependencies;
    }

    private static void checkSelection(Target target, List<Action> actions) {
        for (var action : actions) {
            if (action instanceof Action.Repeat repeat) {
                if (repeat.effects().stream().anyMatch(a -> a instanceof Action.Projectile p && p.carry()))
                    throw new IllegalArgumentException("Cannot repeat a carried projectile");
                checkSelection(target, repeat.effects());
            }
            if (action instanceof Action.Telegraph t && target != (t.anchor() == AreaAnchor.POINT ? Target.POINT : Target.AIM))
                throw new IllegalArgumentException("Telegraph anchor must match aim or point");
            if (action instanceof Action.Area area && area.target() == AreaTarget.MOB_PLAYERS
                    && !(target == Target.POINT && area.anchor() == AreaAnchor.POINT
                    || (target == Target.SELF || target == Target.AIM) && area.atCaster()))
                throw new IllegalArgumentException("mob_players area requires self/aim at caster or point at point");
            if (action instanceof Action.Zone zone && zone.spec().target() == AreaTarget.MOB_PLAYERS
                    && !(target == Target.POINT && zone.spec().anchor() == AreaAnchor.POINT
                    || target == Target.SELF && zone.spec().atCaster()))
                throw new IllegalArgumentException("mob_players zone requires self or point");
            if (action instanceof Action.Projectile p) {
                if (target != Target.POINT && (p.spec().arcHeight() != 0 || p.aimHeight() != 0))
                    throw new IllegalArgumentException("arcHeight and aimHeight require target: point");
                if (target == Target.POINT && (p.spec().turnDegreesPerTick() != 0
                        || p.spec().arcHeight() > 0 && (p.yaw() != 0 || p.pitch() != 0)))
                    throw new IllegalArgumentException("Point shots cannot turn, arcing shots cannot have offsets");
                if (p.mobPlayers() && target != Target.AIM && target != Target.MOB_PLAYER && target != Target.POINT)
                    throw new IllegalArgumentException("mob_players projectile requires aim, point or mob_player");
                for (var child : p.onHit()) {
                    AreaTarget recipients = child instanceof Action.Area area ? area.target()
                            : child instanceof Action.Zone zone ? zone.spec().target() : null;
                    if (recipients != null && (recipients == AreaTarget.MOB_PLAYERS) != (p.mobPlayers() || target == Target.MOB_PLAYER))
                        throw new IllegalArgumentException("Projectile and impact must use the same mob_players mode");
                }
            }
            if (target == Target.MOB_PLAYER && (action instanceof Action.Chain || action instanceof Action.Spawn
                    || action instanceof Action.Command || action instanceof Action.Area || action instanceof Action.Zone))
                throw new IllegalArgumentException("mob_player requires directed effects");
        }
    }

    private static void checkPoint(Target target, Action.Fx preparation, List<Action> actions) {
        boolean point = target == Target.POINT;
        if (preparation != null) {
            if (!point && preparation.at() == Action.Fx.Anchor.POINT)
                throw new IllegalArgumentException("Preparation FX at point requires target: point");
            if (point && preparation.at() == Action.Fx.Anchor.TARGET)
                throw new IllegalArgumentException("Point preparation FX requires point, caster or origin");
        }
        boolean used = false;
        for (var action : actions) {
            if (action instanceof Action.Repeat repeat && point) {
                checkPoint(target, null, repeat.effects());
                used = true;
                continue;
            }
            if (point && action instanceof Action.Projectile) {
                used = true;
                continue;
            }
            boolean anchored = action instanceof Action.Telegraph warning && warning.anchor() == AreaAnchor.POINT
                    || action instanceof Action.Area area && area.anchor() == AreaAnchor.POINT
                    || action instanceof Action.Zone zone && zone.spec().anchor() == AreaAnchor.POINT
                    || action instanceof Action.Fx fx && fx.at() == Action.Fx.Anchor.POINT;
            if (anchored && !point) throw new IllegalArgumentException("at: point requires target: point");
            used |= anchored;
            if (!point || anchored || action instanceof Action.Delay) continue;
            if (action instanceof Action.Fx fx && fx.at() != Action.Fx.Anchor.TARGET) continue;
            throw new IllegalArgumentException("Point skills require area or zone at: point, delay or non-entity-targeted FX");
        }
        if (point && !used) throw new IllegalArgumentException("Point skill requires a release action at: point");
    }

    private static void checkOffsets(List<Action> actions) {
        for (var action : actions) {
            if (action instanceof Action.Projectile p && (p.yaw() != 0 || p.pitch() != 0))
                throw new IllegalArgumentException("Projectile offsets require target: aim");
            if (action instanceof Action.Repeat repeat) checkOffsets(repeat.effects());
        }
    }

    private static boolean checkAim(List<Action> actions) {
        boolean fired = false;
        for (var action : actions) {
            switch (action) {
                case Action.Projectile shot -> {
                    if (shot.spec().turnDegreesPerTick() != 0)
                        throw new IllegalArgumentException("Aimed projectiles cannot use turnRate");
                    fired = true;
                }
                case Action.Delay ignored -> {}
                case Action.Telegraph ignored -> fired = true;
                case Action.Motion move -> {
                    if (move.spec().kind() != MotionSpec.Kind.DASH)
                        throw new IllegalArgumentException("Pull and knockback require an actual target");
                    fired = true;
                }
                case Action.Repeat repeat -> fired |= checkAim(repeat.effects());
                case Action.Area area -> {
                    if (!area.atCaster()) throw new IllegalArgumentException("Aimed areas require at: caster");
                    fired = true;
                }
                case Action.Fx fx -> {
                    if (fx.at() == Action.Fx.Anchor.TARGET)
                        throw new IllegalArgumentException("Aimed FX requires caster or origin before impact");
                }
                default -> throw new IllegalArgumentException("Aimed skills only support projectile, area, dash, delay, repeat and caster FX before impact");
            }
        }
        return fired;
    }

    private static void checkAlly(List<Action> actions) {
        for (Action action : actions) {
            switch (action) {
                case Action.Delay ignored -> {}
                case Action.Repeat repeat -> AreaTarget.ALLIES.validate(repeat.effects());
                case Action.Area area -> {
                    if (area.target() == AreaTarget.ENEMIES)
                        throw new IllegalArgumentException("Ally skills require a friendly area");
                }
                default -> AreaTarget.ALLIES.validate(List.of(action));
            }
        }
    }

    private static void checkSelf(List<Action> actions) {
        for (var action : actions) {
            switch (action) {
                case Action.Motion ignored -> throw new IllegalArgumentException("Movement requires a distinct target");
                case Action.Damage ignored -> throw new IllegalArgumentException("Self cast cannot damage itself");
                case Action.Chain ignored -> throw new IllegalArgumentException("Chain needs an enemy target");
                case Action.Projectile ignored -> throw new IllegalArgumentException("Projectile needs an aim target");
                case Action.Repeat repeat -> checkSelf(repeat.effects());
                case Action.Branch branch -> {
                    checkSelf(branch.thenActions());
                    checkSelf(branch.elseActions());
                }
                case Action.Area area -> {
                    var shape = area.shape();
                    if (shape instanceof AreaShape.Cone
                            || shape instanceof AreaShape.Capsule
                            || shape instanceof AreaShape.Sector)
                        throw new IllegalArgumentException("Directional area needs an aim target");
                }
                default -> {}
            }
        }
    }

    private static int steps(List<Action> release, int depth, ReleasePlan.Dependencies dependencies) {
        return steps(release, depth, dependencies, false);
    }

    private static int steps(List<Action> release, int depth, ReleasePlan.Dependencies dependencies,
                             boolean objectReaction) {
        if (depth > 12) throw new IllegalArgumentException("Action nesting exceeds 12");

        int steps = 0;
        for (Action action : release) {
            if (action instanceof Action.Area area && area.target() == AreaTarget.MOB_PLAYERS
                    || action instanceof Action.Zone zone && zone.spec().target() == AreaTarget.MOB_PLAYERS
                    || action instanceof Action.Projectile projectile && projectile.mobPlayers())
                dependencies.mobPlayers = true;
            if (action instanceof Action.Fx fx && fx.locator() != null) dependencies.locators.add(fx.locator());
            if (action instanceof Action.Projectile shot && shot.locator() != null) dependencies.locators.add(shot.locator());
            steps += switch (action) {
                case Action.Spawn spawn -> {
                    if (spawn.spec().motion() != null && spawn.spec().motion().damage() > 0)
                        dependencies.implicit.addAll(dev.tickstage.skill.core.combat.DamagePipeline.builtinAttributes("physical"));
                    yield spawn.count() * (1 + steps(spawn.spec().onDamage(), depth + 1, dependencies, true));
                }
                case Action.Write write -> {
                    dependencies.variable(write.key(), objectReaction);
                    dependencies.formula(write.value(), objectReaction);
                    yield 1;
                }
                case Action.Extension effect -> {
                    effect.args().values().forEach(formula -> dependencies.formula(formula, objectReaction));
                    var previous = dependencies.contracts.putIfAbsent(effect.id(), effect.signature());
                    if (previous != null && !previous.equals(effect.signature()))
                        throw new IllegalArgumentException("Conflicting parameters for " + effect.id());
                    yield 1;
                }
                case Action.Damage d -> {
                    dependencies.damage(d);
                    yield 1 + steps(d.onDamage(), depth + 1, dependencies);
                }
                case Action.Resource change -> {
                    dependencies.resources.add(change.id());
                    if (change.self()) dependencies.casterResources.add(change.id());
                    yield 1;
                }
                case Action.Heal heal -> {
                    dependencies.formula(heal.amount(), objectReaction);
                    yield 1;
                }
                case Action.Status status -> {
                    dependencies.damage(status.definition().periodic());
                    dependencies.damage(status.definition().onFull());
                    yield 1;
                }
                case Action.Branch b -> {
                    b.condition().variables().forEach(key -> dependencies.variable(key, objectReaction));
                    dependencies.explicit.addAll(b.condition().attributes());
                    dependencies.resources.addAll(b.condition().resources());
                    yield 1 + Math.max(steps(b.thenActions(), depth + 1, dependencies, objectReaction),
                            steps(b.elseActions(), depth + 1, dependencies, objectReaction));
                }
                case Action.Zone zone -> {
                    var z = zone.spec();
                    dependencies.selection(z.target(), z.selection().where());
                    int edges = steps(z.onEnter(), depth + 1, dependencies) + steps(z.onExit(), depth + 1, dependencies);
                    int resolution = 0;
                    if (z.onResolve() != null) {
                        dependencies.resolving = true;
                        resolution = z.limit() * steps(z.onResolve().members(), depth + 1, dependencies);
                        dependencies.resolving = false;
                        var fallback = z.onResolve().otherwise();
                        if (fallback != null) {
                            dependencies.selection(fallback.target(), fallback.selection().where());
                            resolution = Math.max(resolution, fallback.limit() * steps(fallback.effects(), depth + 1, dependencies));
                        }
                    }
                    yield resolution + z.limit() * (edges + steps(z.onPulse(), depth + 1, dependencies) + steps(z.onExpire(), depth + 1, dependencies));
                }
                case Action.Area a -> {
                    dependencies.selection(a.target(), a.selection().where());
                    yield a.limit() * steps(a.effects(), depth + 1, dependencies);
                }
                case Action.Repeat r -> r.count() * steps(r.effects(), depth + 1, dependencies);
                case Action.Projectile p -> 1 + (1 + p.spec().pierce()) * steps(p.onHit(), depth + 1, dependencies);
                case Action.Chain c -> c.maxTargets() * steps(c.effects(), depth + 1, dependencies);
                default -> 1;
            };
            if (steps > 1024) throw new IllegalArgumentException("Expanded action count exceeds 1024");
        }
        return steps;
    }

    static void checkSocket(String name) {
        if (!name.matches("[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,95}"))
            throw new IllegalArgumentException("Invalid model name: " + name);
    }

    public static void checkId(String id) {
        if (id.length() > 96 || !ID.matcher(id).matches()) throw new IllegalArgumentException("Invalid id: " + id);
    }

    static void checkRange(double value) {
        if (!(value > 0 && value <= 64)) throw new IllegalArgumentException("Range must be in (0,64]");
    }

    static void checkTicks(int ticks, int min) {
        if (ticks < min || ticks > 72000) throw new IllegalArgumentException("Invalid duration: " + ticks);
    }
}
