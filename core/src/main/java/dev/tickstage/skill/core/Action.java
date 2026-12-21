package dev.tickstage.skill.core;

import dev.tickstage.skill.core.status.StatusDefinition;
import dev.tickstage.skill.core.projectile.ProjectileSpec;
import dev.tickstage.skill.core.geometry.AreaShape;
import dev.tickstage.skill.core.geometry.AreaAnchor;
import dev.tickstage.skill.core.geometry.AreaTarget;
import dev.tickstage.skill.core.geometry.AreaQuery.Selection;
import dev.tickstage.skill.core.zone.ZoneSpec;
import dev.tickstage.skill.core.motion.MotionSpec;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public sealed interface Action {
    record Spawn(dev.tickstage.skill.core.object.ObjectSpec spec, int count) implements Action {
        public Spawn {
            Objects.requireNonNull(spec);
            if (count < 1 || count > 64) throw new IllegalArgumentException("Expected 1..64 objects");
        }
    }

    record Command(String group, String verb) implements Action {
        public Command { Skill.checkId(group); Skill.checkId(verb); }
    }

    record Write(dev.tickstage.skill.core.variable.Variables.Key key, Formula value, boolean add) implements Action {
        public Write { Objects.requireNonNull(key); Objects.requireNonNull(value); }
    }

    record Damage(Formula amount, String type, double lifeSteal, List<Action> onDamage) implements Action {
        public Damage(Formula amount, String type) { this(amount, type, 0, List.of()); }

        public Damage {
            Objects.requireNonNull(amount);
            Skill.checkId(type);
            if (!(lifeSteal >= 0 && lifeSteal <= 1)) throw new IllegalArgumentException("Invalid life steal");
            onDamage = onDamage.isEmpty() ? List.of() : immediate(onDamage, false);
        }
    }

    record Extension(ExtensionSignature signature, Map<String, Formula> args,
                     Map<String, String> options) implements Action {
        public Extension(String id, Map<String, Formula> args, Map<String, String> options) {
            this(new ExtensionSignature(id, args.keySet(), options.keySet()), args, options);
        }

        public Extension {
            args = Map.copyOf(args);
            options = Map.copyOf(options);
            if (!args.keySet().equals(signature.args()) || !options.keySet().equals(signature.options()))
                throw new IllegalArgumentException("Extension signature mismatch");
            for (String value : options.values()) {
                if (value.isBlank() || value.length() > 128 || value.chars().anyMatch(Character::isISOControl))
                    throw new IllegalArgumentException("Expected a nonblank extension option of up to 128 characters without controls");
            }
        }

        public String id() { return signature.id(); }
    }

    record Heal(Formula amount, boolean self) implements Action {
        public Heal { Objects.requireNonNull(amount); }
    }

    record Fx(String id, Anchor at, Asset asset, String locator) implements Action {
        public Fx(String id, Anchor at, Asset asset) { this(id, at, asset, null); }
        public static final String LIGHTNING = "lightning_arc", RING = "tickstage:guard_ring", CHIME = "tickstage:chime";
        public static final String BOUNDARY = "tickstage:boundary";
        private static final java.util.Set<String> INSTANT = java.util.Set.of(LIGHTNING, RING, CHIME,
                "tickstage:vortex", "tickstage:solar", "tickstage:aegis", "tickstage:bloom", "tickstage:thunder", "tickstage:wind");
        public static boolean instant(String id) { return INSTANT.contains(id); }
        public static boolean reserved(String id) { return BOUNDARY.equals(id) || instant(id); }

        public interface Asset { String id(); }
        public enum Anchor { CASTER, TARGET, ORIGIN, POINT }
        public Fx(String id, Anchor at) { this(id, at, null); }
        public Fx(String id) { this(id, Anchor.TARGET); }
        public Fx {
            Skill.checkId(id);
            Objects.requireNonNull(at);
            if (locator != null) {
                Skill.checkSocket(locator);
                if (at != Anchor.CASTER) throw new IllegalArgumentException("Locator FX requires at: caster");
            }
            if (asset != null && !id.equals(asset.id())) throw new IllegalArgumentException("Mismatched FX asset");
        }
    }

    record Status(StatusDefinition definition, int stacks, boolean self) implements Action {
        public Status {
            Objects.requireNonNull(definition);
            if (stacks < 1 || stacks > 1024) throw new IllegalArgumentException("Invalid stacks");
        }
    }

    record RemoveStatus(String id, boolean self) implements Action {
        public RemoveStatus { Skill.checkId(id); }
    }

    record Telegraph(AreaShape shape, AreaAnchor anchor) implements Action {
        public Telegraph {
            if (!(anchor == AreaAnchor.CASTER && shape instanceof AreaShape.Sector
                    || anchor == AreaAnchor.POINT && shape instanceof AreaShape.Cylinder))
                throw new IllegalArgumentException("Expected caster sector or point cylinder telegraph");
        }
    }

    record Projectile(ProjectileSpec spec, List<Action> onHit, double yaw, double pitch, boolean mobPlayers,
                      String locator, String hitGroup, Fx flightFx, double aimHeight, boolean carry) implements Action {
        public Projectile(ProjectileSpec spec, List<Action> onHit, double yaw, double pitch, boolean mobPlayers) {
            this(spec, onHit, yaw, pitch, mobPlayers, null, null, null, 0, false);
        }
        public Projectile(ProjectileSpec spec, List<Action> onHit, double yaw, double pitch) {
            this(spec, onHit, yaw, pitch, false);
        }
        public Projectile(ProjectileSpec spec, List<Action> onHit) { this(spec, onHit, 0, 0); }

        int reservedZones() {
            return (int) onHit.stream().filter(Zone.class::isInstance).count() * (1 + spec.pierce());
        }

        public Projectile {
            if (locator != null) Skill.checkSocket(locator);
            if (hitGroup != null) Skill.checkId(hitGroup);
            if (!(aimHeight >= 0 && aimHeight <= 8)) throw new IllegalArgumentException("Invalid aimHeight");
            if (carry && (flightFx == null || locator == null))
                throw new IllegalArgumentException("carry requires flightFx and locator");
            if (flightFx != null && Fx.reserved(flightFx.id()))
                throw new IllegalArgumentException("flightFx must reference a Studio effect");
            Objects.requireNonNull(spec);
            if (!(yaw >= -180 && yaw <= 180 && pitch >= -90 && pitch <= 90))
                throw new IllegalArgumentException("Expected projectile yaw in [-180,180] and pitch in [-90,90]");
            onHit = List.copyOf(onHit);
            if (onHit.isEmpty() || onHit.size() > 16) throw new IllegalArgumentException("Expected 1..16 impact effects");
            for (var action : onHit) {
                if (action instanceof Fx fx && fx.at() == Fx.Anchor.POINT) continue;
                if (action instanceof Area area && area.anchor() == AreaAnchor.POINT
                        || action instanceof Zone zone && zone.spec().anchor() == AreaAnchor.POINT) continue;
                if (spec.impactBlocks()) throw new IllegalArgumentException("Block impact requires point FX, area or zone");
                immediate(List.of(action), false);
            }
        }
    }

    record Resource(String id, double delta, boolean self) implements Action {
        public Resource {
            Skill.checkId(id);
            if (!Double.isFinite(delta) || delta == 0) throw new IllegalArgumentException("Invalid change");
        }
    }

    record EndZone(String key, boolean expire) implements Action {
        public EndZone { Skill.checkId(key); }
    }

    record Zone(ZoneSpec spec) implements Action {
        public Zone { Objects.requireNonNull(spec); }
    }

    record Area(AreaShape shape, AreaAnchor anchor, int limit, boolean sight, List<Action> effects,
                AreaTarget target, Selection selection) implements Action {
        public boolean atCaster() { return anchor == AreaAnchor.CASTER; }

        public Area {
            Objects.requireNonNull(selection);
            Objects.requireNonNull(shape);
            Objects.requireNonNull(anchor);
            if (anchor == AreaAnchor.POINT && !(shape instanceof AreaShape.Sphere
                    || shape instanceof AreaShape.Cylinder || shape instanceof AreaShape.Box))
                throw new IllegalArgumentException("Point areas require sphere, cylinder or box");
            if (limit < 1 || limit > 64) throw new IllegalArgumentException("Expected 1..64 targets");
            effects = immediate(effects, false);
            target.validate(effects);
        }
    }

    record Branch(Condition condition, List<Action> thenActions, List<Action> elseActions) implements Action {
        public Branch {
            Objects.requireNonNull(condition);
            thenActions = immediate(thenActions, false, true);
            elseActions = elseActions.isEmpty() ? List.of() : immediate(elseActions, false, true);
        }
    }

    record Motion(MotionSpec spec) implements Action {
        public Motion { Objects.requireNonNull(spec); }
    }

    record Delay(int ticks) implements Action {
        public Delay { Skill.checkTicks(ticks, 1); }
    }

    record Repeat(int count, int intervalTicks, List<Action> effects) implements Action {
        public Repeat {
            if (count < 1 || count > 64) throw new IllegalArgumentException("Expected 1..64 repeats");
            Skill.checkTicks(intervalTicks, 1);
            effects = immediate(effects, true);
        }
    }

    record Chain(int maxTargets, double radius, int intervalTicks, List<Action> effects) implements Action {
        public Chain {
            if (maxTargets < 1 || maxTargets > 16) throw new IllegalArgumentException("Expected 1..16 targets");
            Skill.checkRange(radius);
            Skill.checkTicks(intervalTicks, 1);
            effects = immediate(effects, false);
        }
    }

    static List<Action> immediate(List<Action> effects, boolean launches) {
        return immediate(effects, launches, false);
    }

    private static List<Action> immediate(List<Action> effects, boolean launches, boolean branch) {
        var copy = List.copyOf(effects);
        if (copy.isEmpty() || copy.size() > 16) throw new IllegalArgumentException("Expected 1..16 effects");
        for (Action effect : copy) {
            if (effect instanceof Fx fx && fx.at == Fx.Anchor.POINT)
                throw new IllegalArgumentException("Point FX must be a top-level action");
            if (launches && (effect instanceof Projectile || effect instanceof Telegraph
                    || effect instanceof Area area && area.target() == AreaTarget.MOB_PLAYERS)) continue;
            if (branch && effect instanceof Write write
                    && write.key().scope() == dev.tickstage.skill.core.variable.Variables.Scope.OBJECT) continue;
            if (effect instanceof Motion motion && motion.spec().kind() != MotionSpec.Kind.DASH) continue;
            if (!(effect instanceof Extension || effect instanceof Heal || effect instanceof Branch || effect instanceof Fx || effect instanceof Damage || effect instanceof Resource || effect instanceof Status || effect instanceof RemoveStatus))
                throw new IllegalArgumentException("Expected an immediate effect");
        }
        return copy;
    }
}
