package dev.tickstage.skill.core;

import dev.tickstage.skill.core.combat.Attributes;
import dev.tickstage.skill.core.combat.DamagePipeline;
import dev.tickstage.skill.core.geometry.AreaTarget;
import dev.tickstage.skill.core.geometry.GroundPoint;
import dev.tickstage.skill.core.motion.MotionEngine;
import dev.tickstage.skill.core.motion.MotionSpec;
import dev.tickstage.skill.core.resource.ResourcePort;
import dev.tickstage.skill.core.status.StatusEngine;
import dev.tickstage.skill.core.status.StatusInstance;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

final class EffectExecutor {
    record Power(int level, double scale, dev.tickstage.skill.core.variable.Variables variables, long castId) {
        Power(int level, double scale, dev.tickstage.skill.core.variable.Variables vars) { this(level, scale, vars, 0); }
        Power(int level, double scale) { this(level, scale, null); }
        Power snapshot() { return variables == null ? this : new Power(level, scale, variables.copy(), castId); }
        static final Power BASE = new Power(1, 1);
    }

    interface Source {
        boolean running();
        boolean permitsHealing();
        default boolean permitsRecipient(UUID victim) { return false; }
    }

    private record Guard(UUID owner, BooleanSupplier ownerPermit, Predicate<UUID> permit, boolean mobPlayers) {
        boolean authorized() {
            try {
                return ownerPermit == null || ownerPermit.getAsBoolean();
            } catch (RuntimeException | LinkageError failure) {
                return false;
            }
        }

        boolean permits(UUID victim) {
            try {
                return authorized() && permit.test(victim);
            } catch (RuntimeException | LinkageError failure) {
                return false;
            }
        }
    }
    private final Map<Long, Guard> guards = new java.util.HashMap<>();

    void guard(long id, UUID owner, BooleanSupplier ownerPermit, Predicate<UUID> permit, boolean mobPlayers) {
        guards.put(id, new Guard(owner, mobPlayers ? ownerPermit : null, permit, mobPlayers));
    }

    void pruneGuards(java.util.function.BiPredicate<UUID, Long> drained) {
        guards.entrySet().removeIf(e -> drained.test(e.getValue().owner, e.getKey()));
    }

    boolean authorized(long id) {
        var guard = guards.get(id);
        return guard != null && guard.authorized();
    }

    boolean permitsRecipient(long id, UUID target) {
        Guard guard = guards.get(id);
        return guard != null && guard.mobPlayers && allowed(id, guard.owner, target);
    }

    boolean allowed(long id, UUID caster, UUID target) {
        Guard guard = guards.get(id);
        if (guard == null || caster.equals(target)) return true;
        return guard.owner.equals(caster) && guard.permits(target);
    }

    private record PlaybackKey(UUID owner, long castId, String skill) {}
    private final java.util.Map<UUID,PlaybackKey> playback = new java.util.HashMap<>();

    void pruneFx() {
        playback.keySet().removeIf(id -> !world.fxActive(id));
    }

    int activeFx(UUID owner, long id) {
        int count = 0;
        for (var key : playback.values()) if (key.owner.equals(owner) && key.castId == id) count++;
        return count;
    }

    int stopFx(UUID owner, long id) {
        return stopFx(key -> (owner == null || owner.equals(key.owner)) && (id == 0 || id == key.castId));
    }

    int clearSkills(Set<String> ids) {
        return stopFx(key -> ids.contains(key.skill));
    }

    private int stopFx(Predicate<PlaybackKey> filter) {
        if (playback.isEmpty()) return 0;
        var stopping = playback.entrySet().stream().filter(e -> filter.test(e.getValue()))
                .map(Map.Entry::getKey).toList();
        for (var key : stopping) {
            var origin = playback.remove(key);
            if (origin == null) continue;
            try { world.stopPreparationFx(key); }
            catch (RuntimeException failure) {
                try { world.onError(origin.owner, origin.skill, failure); }
                catch (RuntimeException ignored) {  }
            }
        }
        return stopping.size();
    }

    private final CombatWorld world;
    private final CombatDispatch dispatch;
    private final ResourcePort resources;
    private final StatusEngine statuses;
    private final MotionEngine motions;
    private final Predicate<UUID> rooted;
    private final LongSupplier clock;
    private final DamagePipeline damage;
    private final Formula.Context values;

    EffectExecutor(CombatWorld world, CombatDispatch dispatch, Attributes attributes, ResourcePort resources,
                   StatusEngine statuses, MotionEngine motions, Predicate<UUID> rooted, LongSupplier clock,
                   dev.tickstage.skill.core.zone.ZoneEngine zones) {
        this.world = world;
        this.dispatch = dispatch;
        this.resources = resources;
        this.statuses = statuses;
        this.motions = motions;
        this.rooted = rooted;
        this.clock = clock;
        damage = Objects.requireNonNull(world.damagePipeline(attributes));
        values = new Formula.Context() {
            public double get(UUID actor, String key) { return attributes.get(actor, key); }
            public double resource(UUID actor, String id) { return resources.amount(actor, id, clock.getAsLong()); }
            public boolean inZone(UUID source, UUID target, String id) { return zones.contains(source, target, id); }
            public int stacks(UUID source, UUID target, String id) { return statuses.stacks(source, target, id); }
        };
    }

    boolean objectImpact(UUID owner, UUID target, String skill, double amount, long castId, long objectId, BooleanSupplier current) {
        if (!current.getAsBoolean() || !allowed(castId, owner, target)) return false;
        var result = damage.apply(new DamageRequest(owner, target, skill, amount, "physical", castId, objectId),
                () -> current.getAsBoolean() && allowed(castId, owner, target) && current.getAsBoolean());
        return result.outcome() == DamageResult.Outcome.APPLIED && result.healthLost() > 0;
    }

    void statusDamage(StatusInstance status, Action.Damage hit, boolean periodic) {
        UUID caster = status.source(), target = status.target();
        String id = status.definition().id();
        if (!world.active(caster) || !world.active(target) || !allowed(status.castId(), caster, target)) {
            statuses.remove(caster, target, id);
            return;
        }
        double amount = hit.amount().evaluateWith(values, caster, target);
        if (periodic) amount *= status.stacks();
        Guard guard = guards.get(status.castId());
        if (amount > 0 && statuses.current(status))
            damage.apply(new DamageRequest(caster, target, id, amount, hit.type(), status.castId(), 0,
                    guard != null && guard.mobPlayers && !caster.equals(target)),
                    () -> statuses.current(status) && allowed(status.castId(), caster, target) && statuses.current(status));
    }

    boolean matches(Power power, UUID caster, UUID target, Condition where) {
        if (where == null) return true;
        var context = power.variables == null ? values : power.variables.bind(values);
        return where.test(context, caster, target, power.level);
    }

    Batch batch(UUID caster, UUID origin, UUID target, String id, Source source,
                Power power, AreaTarget selection, GroundPoint point) {
        return new Batch(caster, origin, target, id, source, power, selection, point);
    }

    final class Batch implements BooleanSupplier {
        private final UUID caster, origin, target;
        private final String id;
        private final Source source;
        private final Power power;
        private final Formula.Context values;
        private final AreaTarget selection;
        private final GroundPoint point;

        private Batch(UUID caster, UUID origin, UUID target, String id, Source source,
                      Power power, AreaTarget selection, GroundPoint point) {
            this.caster = caster;
            this.origin = origin;
            this.target = target;
            this.id = id;
            this.source = source;
            this.power = power;
            this.values = power.variables == null ? EffectExecutor.this.values : power.variables.bind(EffectExecutor.this.values);
            this.selection = selection;
            this.point = point;
        }

        private boolean current() {
            return dispatch.current(caster, origin, target) && (source == null || source.running());
        }

        @Override public boolean getAsBoolean() {
            if (selection != AreaTarget.MOB_PLAYERS) return current() && allowed(power.castId, caster, target) && current();
            return current() && (source == null ? permitsRecipient(power.castId, target) : source.permitsRecipient(target)) && current();
        }

        private boolean permitted() {
            return selection == null || selection == AreaTarget.ENEMIES
                    || selection.permits(world.areas(), caster, target);
        }

        void run(List<Action> actions) {
            for (var action : actions) {
                if (!current() || !world.active(caster) || !world.active(target)) return;
                apply(action);
            }
        }

        void runObjectReaction(List<Action> actions) {
            if (dispatch.current(target) && world.active(target)) {
                run(actions);
                return;
            }
            if (!dispatch.current(caster) || !world.active(caster) || !source.running()) return;
            updateAfterKill(actions);
        }

        private void updateAfterKill(List<Action> actions) {
            for (var action : actions) {
                if (action instanceof Action.Write write) {
                    var f = write.value();
                    if (f.attributes().isEmpty() && f.statuses().isEmpty() && f.resources().isEmpty())
                        writeVariable(write, f.number(values, caster, target, power.level));
                } else if (action instanceof Action.Branch branch) {
                    var test = branch.condition();
                    if (test.attributes().isEmpty() && test.statuses().isEmpty() && test.resources().isEmpty())
                        updateAfterKill(test.test(values, caster, target, power.level)
                                ? branch.thenActions() : branch.elseActions());
                }
            }
        }

        private void writeVariable(Action.Write write, double value) {
            if (write.add()) power.variables.add(write.key(), value);
            else power.variables.set(write.key(), value);
        }

        void apply(Action action) {
            if (!permitted() || !current()) return;
            if ((selection != AreaTarget.MOB_PLAYERS || !(action instanceof Action.Damage))
                    && (!allowed(power.castId, caster, target) || !current())) return;
            switch (action) {
                case Action.Write write -> {
                    double n = write.value().number(values, caster, target, power.level);
                    if (!current()) return;
                    writeVariable(write, n);
                }
                case Action.Branch branch -> run(branch.condition().test(values, caster, target, power.level)
                        ? branch.thenActions() : branch.elseActions());
                case Action.Damage hit -> hit(hit);
                case Action.Extension extension -> invoke(extension);
                case Action.Heal heal -> {
                    double amount = heal.amount().evaluateWith(values, caster, target, power.level) * power.scale;
                    if (amount > 0 && current() && permitted() && (source == null || source.permitsHealing()) && current())
                        world.heal(caster, heal.self() ? caster : target, amount);
                }
                case Action.Motion move -> {
                    UUID mover = move.spec().kind() == MotionSpec.Kind.DASH ? caster : target;
                    if (rooted.test(mover)) return;
                    if (selection == AreaTarget.MOB_PLAYERS) {
                        var guard = guards.get(power.castId);
                        if (guard != null && guard.mobPlayers && guard.owner.equals(caster)
                                && guard.permits(target) && current())
                            motions.start(caster, target, move.spec(), id, power.castId, guard::permits);
                    } else motions.start(caster, target, move.spec(), id, power.castId);
                }
                case Action.Resource resource -> resources.add(resource.self() ? caster : target,
                        resource.id(), resource.delta(), clock.getAsLong());
                case Action.Status s -> statuses.apply(caster, s.self() ? caster : target, s.definition(), s.stacks(), power.castId, id);
                case Action.RemoveStatus s -> statuses.remove(caster, s.self() ? caster : target, s.id());
                case Action.Fx fx -> show(fx);
                default -> throw new IllegalArgumentException("Unsupported effect: " + action);
            }
        }

        private void hit(Action.Damage hit) {
            double amount = hit.amount().evaluateWith(values, caster, target, power.level) * power.scale;
            if (amount <= 0 || !current() || !world.active(caster) || !world.active(target) || !current()) return;
            var result = damage.apply(new DamageRequest(caster, target, id, amount, hit.type(), power.castId, 0,
                    selection == AreaTarget.MOB_PLAYERS), this);
            if (result.outcome() != DamageResult.Outcome.APPLIED || result.healthLost() <= 0) return;
            if (!dispatch.current(caster) || !world.active(caster) || source != null && !source.running()) return;
            if (hit.lifeSteal() > 0) world.heal(caster, caster, result.healthLost() * hit.lifeSteal());
            if (!hit.onDamage().isEmpty()) run(hit.onDamage());
        }

        private void invoke(Action.Extension extension) {
            try {
                var signature = extension.signature();
                if (!world.extensionAvailable(signature)) return;
                Map<String, Double> args = extension.args().isEmpty() ? Map.of() : new HashMap<>();
                for (var arg : extension.args().entrySet()) {
                    if (!current()) return;
                    args.put(arg.getKey(), arg.getValue().number(values, caster, target, power.level));
                }
                if (!world.active(caster) || !world.active(target) || !current()) return;
                world.extension(new ExtensionCall(signature, caster, origin, target, id, clock.getAsLong(), power.level,
                        power.scale, args, extension.options(), point));
            } catch (RuntimeException error) {
                report(error);
            }
        }

        private void track(UUID playbackId) {
            if (playbackId == null || !world.fxActive(playbackId)) return;
            if (!dispatch.current(caster)) world.stopPreparationFx(playbackId);
            else playback.put(playbackId, new PlaybackKey(caster, power.castId, id));
        }

        private void show(Action.Fx fx) {
            try {
                if (point != null && (fx.at() == Action.Fx.Anchor.POINT
                        || fx.at() == Action.Fx.Anchor.ORIGIN && target != null)) {
                    track(world.pointFx(fx, caster, point, false));
                    return;
                }
                UUID anchor = switch (fx.at()) {
                    case CASTER -> caster;
                    case TARGET -> target;
                    case ORIGIN -> origin;
                    case POINT -> throw new IllegalStateException("Point FX requires a ground anchor");
                };
                track(world.releasedFx(fx, caster, origin, anchor));
            } catch (RuntimeException error) {
                report(error);
            }
        }

        private void report(RuntimeException failure) {
            try {
                world.onError(caster, id, failure);
            } catch (RuntimeException ignored) {
            }
        }
    }
}
