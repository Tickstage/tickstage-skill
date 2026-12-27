package dev.tickstage.skill.compiler;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.object.ObjectSpec;
import dev.tickstage.skill.core.object.movement.PathFrame;
import dev.tickstage.skill.core.object.movement.FormationSpec;
import dev.tickstage.skill.core.object.movement.FormationStage;
import dev.tickstage.skill.core.projectile.Vec3;
import dev.tickstage.skill.core.variable.Variables;
import dev.tickstage.skill.core.Charge;
import dev.tickstage.skill.core.Condition;
import dev.tickstage.skill.core.Formula;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.geometry.AreaAnchor;
import dev.tickstage.skill.core.geometry.AreaShape;
import dev.tickstage.skill.core.geometry.AreaTarget;
import dev.tickstage.skill.core.geometry.AreaQuery;
import dev.tickstage.skill.core.motion.MotionSpec;
import dev.tickstage.skill.core.projectile.ProjectileSpec;
import dev.tickstage.skill.core.status.StatusDefinition;
import dev.tickstage.skill.core.zone.ZoneSpec;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

public final class SkillCompiler {
    private static final Pattern TIME = Pattern.compile("[0-9]+(?:t|(?:[.][0-9]+)?[sm])");

    private final Map<String, StatusDefinition> statuses;
    private final Function<String, Action.Fx.Asset> assets;
    private final FragmentLibrary.Catalog library;

    public SkillCompiler() {
        this(Map.of());
    }

    public SkillCompiler(Map<String, StatusDefinition> statuses) {
        this(statuses, id -> null);
    }

    public SkillCompiler(Map<String, StatusDefinition> statuses, Function<String, Action.Fx.Asset> assets) {
        this.library = FragmentLibrary.Catalog.EMPTY;
        this.assets = java.util.Objects.requireNonNull(assets);
        this.statuses = Map.copyOf(statuses);
        this.statuses.forEach((id, definition) -> {
            if (!id.equals(definition.id())) throw new IllegalArgumentException("Mismatched status id: " + id);
        });
    }

    private SkillCompiler(SkillCompiler base, FragmentLibrary.Catalog library) {
        this.statuses = base.statuses;
        this.assets = base.assets;
        this.library = library;
    }

    public SkillCompiler withLibrary(Path directory, SkillValidation validation) throws IOException {
        return new SkillCompiler(this, new FragmentLibrary(this, directory, validation).load());
    }

    FragmentLibrary.Fragment compileShared(YamlValue effects, FragmentLibrary loader, Map<String, Formula.Argument> params) {
        var compiler = new ActionCompiler(loader, params);
        var actions = compiler.actions(effects, Scope.RELEASE);
        return new FragmentLibrary.Fragment(actions, Set.copyOf(compiler.topLevelKeys), compiler.depth, compiler.expanded);
    }

    public Skill compile(String sourceName, String yaml) {
        return compile(sourceName, yaml, null);
    }

    public Skill compile(String sourceName, String yaml, SkillValidation validation) {
        var root = YamlValue.parse(sourceName, yaml).fields(
                "id", "name", "maxLevel", "target", "cast", "charge", "context", "recovery", "cooldown", "cost", "release", "marks", "fragments");
        String id = identifier(root.require("id"));
        String name = root.get("name") == null ? id : root.get("name").string();
        if (name.length() > 128) throw root.get("name").error("name exceeds 128 characters");

        int maxLevel = root.get("maxLevel") == null ? 1 : root.get("maxLevel").integer(1, 1000);
        double range = 16;
        Skill.Target target = Skill.Target.ENEMY;
        var selection = root.get("target");
        if (selection != null) {
            if (selection.isString()) {
                target = switch (selection.string()) {
                    case "self" -> Skill.Target.SELF;
                    case "aim" -> Skill.Target.AIM;
                    case "point" -> Skill.Target.POINT;
                    default -> throw selection.error("expected self, aim, point or a target mapping");
                };
            } else {
                var fields = selection.fields("type", "range");
                var type = fields.get("type");
                if (type != null) {
                    target = switch (type.string()) {
                        case "enemy" -> Skill.Target.ENEMY;
                        case "mob_player" -> Skill.Target.MOB_PLAYER;
                        case "ally" -> Skill.Target.ALLY;
                        case "point" -> Skill.Target.POINT;
                        default -> throw type.error("expected enemy, mob_player, ally or point");
                    };
                }
                if (fields.get("range") != null) range = distance(fields.get("range"));
            }
        }
        int windup = 0;
        boolean interruptible = true;
        String animation = null, timeline = null;
        YamlValue visual = null;
        if (root.get("cast") != null) {
            var cast = root.get("cast").fields("duration", "interruptible", "fx", "animation", "timeline");
            if (cast.get("timeline") != null) timeline=cast.get("timeline").string();
            if (cast.get("animation") != null) {
                animation = cast.get("animation").string();
                if (cast.get("duration") != null || root.get("charge") != null || root.get("recovery") != null)
                    throw cast.get("animation").error("Animation replaces duration, charge and recovery");
            }
            visual = cast.get("fx");
            if (cast.get("duration") != null) windup = ticks(cast.get("duration"), 0);
            if (cast.get("interruptible") != null) interruptible = cast.get("interruptible").bool();
        }
        Charge charge = root.get("charge") == null ? null : charge(root.get("charge"));
        if (visual != null && windup == 0 && charge == null && animation == null)
            throw visual.error("cast.fx requires a positive duration or charge");
        var castFx = visual == null ? null : fx(visual, Action.Fx.Anchor.CASTER);
        if (target == Skill.Target.AIM && castFx != null && castFx.at() == Action.Fx.Anchor.TARGET)
            throw visual.error("Aimed preparation FX requires caster or origin");
        if (castFx != null && castFx.at() == Action.Fx.Anchor.POINT && target != Skill.Target.POINT)
            throw visual.error("Point preparation FX requires target: point");
        if (target == Skill.Target.POINT && castFx != null && castFx.at() == Action.Fx.Anchor.TARGET)
            throw visual.error("Point preparation FX requires point, caster or origin");
        dev.tickstage.skill.core.SkillContext context = null;
        if (root.get("context") != null) {
            var c = root.get("context").fields("material","weapon","boss","phase","slot","summon");
            Function<String,String> field = k -> c.get(k) == null ? "" : c.get(k).string();
            try {
                context = new dev.tickstage.skill.core.SkillContext(field.apply("material"), field.apply("weapon"),
                        field.apply("boss"), field.apply("phase"), c.require("slot").integer(0,11), field.apply("summon"));
            } catch (IllegalArgumentException e) { throw root.get("context").error(e.getMessage()); }
        }
        var preparation = new Skill.Preparation(windup, interruptible, charge, castFx, animation, timeline, context);
        int recovery = root.get("recovery") == null ? 0
                : ticks(root.get("recovery").fields("duration").require("duration"), 0);
        int cooldown = root.get("cooldown") == null ? 0 : ticks(root.get("cooldown"), 0);
        Map<String, Double> cost = new LinkedHashMap<>();
        if (root.get("cost") != null) {
            var costs = root.get("cost").fields(SkillCompiler::identifier).values();
            if (costs.size() > 16) throw root.get("cost").error("expected at most 16 resource costs");
            costs.forEach((key, value) -> cost.put(key, ResourceCompiler.amount(value, true).doubleValue()));
        }
        YamlValue release = root.require("release");
        List<Action> actions = new ActionCompiler(root, validation).compile(release);
        Skill skill;
        try {
            skill = new Skill(id, name, range, preparation, cooldown, actions, cost, target, recovery, maxLevel);
        } catch (IllegalArgumentException e) {
            throw release.error(e.getMessage());
        }
        if (validation != null) validation.check(sourceName, skill);
        return skill;
    }

    private static Charge charge(YamlValue value) {
        var fields = value.fields("min", "max", "maxScale", "tiers", "stationary");
        int max = ticks(fields.require("max"), 1);
        var minimum = fields.get("min");
        int min = minimum == null ? 0 : ticks(minimum, 0);
        if (min > max) throw minimum.error("charge minimum exceeds maximum");
        var scale = fields.get("maxScale");
        BigDecimal factor = scale == null ? BigDecimal.ONE : new BigDecimal(scale.decimal());
        if (factor.compareTo(BigDecimal.ONE) < 0 || factor.compareTo(BigDecimal.valueOf(16)) > 0)
            throw scale.error("expected maxScale in [1, 16]");
        var tiers = new ArrayList<Charge.Tier>();
        try {
            if (fields.get("tiers") != null) for (var item : fields.get("tiers").sequence(16)) {
                var tier = item.fields("at","scale","radius","timeline");
                tiers.add(new Charge.Tier(ticks(tier.require("at"),0), Double.parseDouble(tier.require("scale").decimal()),
                        tier.get("radius") == null ? 1 : Double.parseDouble(tier.get("radius").decimal()),
                        tier.get("timeline") == null ? null : tier.get("timeline").string()));
            }
            return new Charge(min, max, factor.doubleValue(), tiers, fields.get("stationary") != null && fields.get("stationary").bool());
        } catch (IllegalArgumentException e) { throw value.error(e.getMessage()); }
    }

    private enum Scope {
        RELEASE, TIMELINE, REPEAT, IMMEDIATE, IMPACT, OBJECT_DAMAGE;

        void validateAction(YamlValue key) {
            if (!allows(key.string())) throw key.error("unknown field");
        }

        void validateFx(Action.Fx fx, YamlValue reference) {
            if ((this == IMMEDIATE || this == REPEAT) && fx.at() == Action.Fx.Anchor.POINT)
                throw reference.error("Point FX cannot be nested");
        }

        boolean allows(String key) {
            if (this == OBJECT_DAMAGE) return switch (key) {
                case "if", "then", "else", "fx", "status", "removeStatus", "resource", "heal", "extension", "set", "add" -> true;
                default -> false;
            };
            return switch (key) {
                case "use", "call", "if", "then", "else", "damage", "heal", "fx", "status", "removeStatus",
                        "resource", "extension", "knockback", "pull" -> true;
                case "projectile", "telegraph" -> this != IMMEDIATE && this != IMPACT;
                case "area" -> this != IMMEDIATE;
                case "zone" -> this == RELEASE || this == IMPACT;
                case "dash" -> this == RELEASE || this == TIMELINE;
                case "spawn", "command", "set", "add", "delay", "repeat", "chain", "endZone", "timeline" -> this == RELEASE;
                default -> false;
            };
        }
    }

    private final class ActionCompiler {
        private final Map<String, Integer> marks;
        private final Map<String, FragmentTemplate> fragments;
        private Map<String, Formula.Argument> params;
        private final boolean shared;
        private final List<String> active = new ArrayList<>();
        private final Set<String> checked = new HashSet<>();
        private int expanded;
        private final FragmentLibrary loader;
        private final SkillValidation validation;
        private final Set<String> topLevelKeys;
        private int depth;

        ActionCompiler(FragmentLibrary loader, Map<String, Formula.Argument> params) {
            this.loader = loader;
            this.params = params;
            shared = true;
            validation = null;
            topLevelKeys = new HashSet<>();
            depth = 1;
            marks = Map.of();
            fragments = Map.of();
        }

        ActionCompiler(YamlValue.Fields root, SkillValidation validation) {
            this.validation = validation;
            loader = new FragmentLibrary(SkillCompiler.this, library, validation);
            shared = false;
            params = Map.of();
            topLevelKeys = Set.of();
            marks = TimelineCompiler.marks(root.get("marks"));
            var definitions = root.get("fragments");
            fragments = new LinkedHashMap<>();
            if (definitions != null) definitions.fields(SkillCompiler::identifier).values().forEach((id, body) ->
                    fragments.put(id, FragmentTemplate.local(id, body, SkillCompiler.this, validation)));
        }

        List<Action> compile(YamlValue release) {
            var result = actions(release, Scope.RELEASE);
            fragments.forEach((id, body) -> {
                if (!checked.contains(id)) expand(body, body.effects(), body.defaults(), Scope.RELEASE);
            });
            return result;
        }

        private List<Action> expandLocal(YamlValue reference, Scope scope) {
            var call = FragmentTemplate.Call.parse(reference);
            var definition = fragments.get(call.id());
            if (definition == null) throw reference.error("unknown fragment: " + call.id());
            var args = definition.bind(call, params, SkillCompiler.this, validation);
            return expand(definition, reference, args, scope);
        }

        private List<Action> expand(FragmentTemplate definition, YamlValue reference,
                                    Map<String, Formula.Argument> args, Scope scope) {
            String id = definition.id();
            if (active.contains(id)) throw reference.error("fragment cycle: " + String.join(" -> ", active) + " -> " + id);
            if (active.size() >= 16) throw reference.error("fragment call depth exceeds 16");
            active.add(id);
            var previous = params;
            params = args;
            try {
                var result = actions(definition.effects(), scope);
                if (checked.add(id) || !definition.defaults().isEmpty())
                    FragmentLibrary.validate(definition.effects(), "局部片段 " + id, result, validation);
                return result;
            } finally {
                params = previous;
                active.removeLast();
            }
        }

        private List<Action> expandShared(YamlValue reference, Scope scope) {
            var call = FragmentTemplate.Call.parse(reference);
            String id = call.id();
            var fragment = loader.resolve(call, params);
            if (scope == Scope.REPEAT && fragment.actions().stream().anyMatch(a -> a instanceof Action.Area area
                    && area.target() != AreaTarget.MOB_PLAYERS))
                throw reference.error("shared fragment " + id + " requires mob_players area for repeat");
            for (var key : fragment.topLevelKeys()) {
                if (!scope.allows(key)) throw reference.error("shared fragment " + id + " cannot use " + key + " here");
            }
            if (fragment.topLevelKeys().contains("fx")) {
                for (Action action : fragment.actions())
                    if (action instanceof Action.Fx effect) scope.validateFx(effect, reference);
            }
            int path = (shared ? 1 : active.size()) + fragment.depth();
            if (path > 16) throw reference.error("fragment call depth exceeds 16");
            if (shared) {
                depth = Math.max(depth, path);
                if (scope == Scope.RELEASE) topLevelKeys.addAll(fragment.topLevelKeys());
            }
            expanded += fragment.cost();
            if (expanded > 1024) throw reference.error("fragment expansion exceeds 1024 actions");
            return fragment.actions();
        }

        private List<Action> actions(YamlValue value, Scope scope) {
            int limit = scope == Scope.RELEASE ? 64 : 16;
            var sequence = value.sequence(limit);
            List<Action> actions = new ArrayList<>(sequence.size());
            for (var entry : sequence) {
                var fields = entry.fields(scope::validateAction);
                var call = fields.get("call");
                var use = fields.get("use");
                if (call != null || use != null) {
                    if (fields.values().size() != 1) throw entry.error("expected exactly one action");
                    if (call != null && shared) throw call.error("shared fragments cannot call local fragments");
                    var reference = call != null ? call : use;
                    actions.addAll(call != null ? expandLocal(call, scope) : expandShared(use, scope));
                    if (actions.size() > limit) throw reference.error("expanded sequence exceeds " + limit + " actions");
                    continue;
                }
                if (shared && scope == Scope.RELEASE) topLevelKeys.addAll(fields.values().keySet());
                if ((shared || !active.isEmpty()) && ++expanded > 1024)
                    throw entry.error("fragment expansion exceeds 1024 actions");
                if (fields.get("if") != null) {
                    var branch = entry.fields("if", "then", "else");
                    var condition = branch.require("if");
                    Condition compiled;
                    try {
                        compiled = Condition.compile(condition.string(), params);
                    } catch (IllegalArgumentException error) {
                        throw condition.error(error.getMessage());
                    }
                    checkStatuses(condition, compiled.statuses());
                    actions.add(new Action.Branch(compiled,
                            actions(branch.require("then"), scope == Scope.OBJECT_DAMAGE ? scope : Scope.IMMEDIATE),
                            branch.get("else") == null ? List.of() : actions(branch.get("else"), scope == Scope.OBJECT_DAMAGE ? scope : Scope.IMMEDIATE)));
                    continue;
                }
                if (fields.values().size() != 1) throw entry.error("expected exactly one action");
                var action = fields.values().entrySet().iterator().next();
                var body = action.getValue();
                if (action.getKey().equals("timeline")) {
                    actions.addAll(TimelineCompiler.compile(body, marks, y -> actions(y, Scope.TIMELINE)));
                    continue;
                }
                actions.add(switch (action.getKey()) {
                    case "spawn" -> {
                        var fields2 = body.fields("group", "initial", "verbs", "lifetime", "count", "motion", "onDamage", "maxTargets", "retarget");
                        var follow = fields2.get("onDamage");
                        var steps = follow == null ? List.<Action>of() : actions(follow, Scope.OBJECT_DAMAGE);
                        yield spawn(fields2, steps);
                    }
                    case "command" -> {
                        var command = body.fields("group", "verb");
                        yield new Action.Command(identifier(command.require("group")), identifier(command.require("verb")));
                    }
                    case "set", "add" -> {
                        var write = body.fields("key", "value");
                        var key = write.require("key");
                        Variables.Key variable;
                        try { variable = Variables.Key.parse(key.string()); }
                        catch (IllegalArgumentException error) { throw key.error(error.getMessage()); }
                        if (scope == Scope.OBJECT_DAMAGE && variable.scope() != Variables.Scope.OBJECT)
                            throw key.error("spawn.onDamage writes require var.object.*");
                        yield new Action.Write(variable, formula(write.require("value"), params), action.getKey().equals("add"));
                    }
                    case "damage" -> hit(body);
                    case "dash" -> motion(body, MotionSpec.Kind.DASH);
                    case "knockback" -> motion(body, MotionSpec.Kind.KNOCKBACK);
                    case "pull" -> motion(body, MotionSpec.Kind.PULL);
                    case "heal" -> heal(body, params);
                    case "resource" -> resource(body);
                    case "extension" -> extension(body, params);
                    case "status" -> status(body, false);
                    case "removeStatus" -> status(body, true);
                    case "fx" -> {
                        var effect = fx(body, Action.Fx.Anchor.TARGET);
                        scope.validateFx(effect, body);
                        yield effect;
                    }
                    case "telegraph" -> {
                        var f = body.fields("at", "shape", "radius", "height", "angle");
                        var anchor = areaAnchor(f.require("at"), AreaAnchor.CASTER);
                        yield new Action.Telegraph(areaShape(f, anchor == AreaAnchor.POINT), anchor);
                    }
                    case "area" -> {
                        var area = area(body);
                        if (scope == Scope.IMPACT && area.anchor() != AreaAnchor.POINT)
                            throw body.error("projectile impact area requires at: point");
                        if (scope == Scope.REPEAT && area.target() != AreaTarget.MOB_PLAYERS)
                            throw body.error("repeat area requires mob_players");
                        yield area;
                    }
                    case "zone" -> {
                        var zone = zone(body);
                        if (scope == Scope.IMPACT && zone.spec().anchor() != AreaAnchor.POINT)
                            throw body.error("projectile impact zone requires at: point");
                        yield zone;
                    }
                    case "endZone" -> endZone(body);
                    case "projectile" -> projectile(body);
                    case "delay" -> new Action.Delay(ticks(body, 1));
                    case "repeat" -> {
                        var repeat = body.fields("count", "interval", "effects");
                        yield new Action.Repeat(repeat.require("count").integer(1, 64),
                                ticks(repeat.require("interval"), 1), actions(repeat.require("effects"), Scope.REPEAT));
                    }
                    case "chain" -> {
                        var chain = body.fields("maxTargets", "radius", "interval", "effects");
                        yield new Action.Chain(chain.require("maxTargets").integer(1, 16),
                                distance(chain.require("radius")), ticks(chain.require("interval"), 1),
                                actions(chain.require("effects"), Scope.IMMEDIATE));
                    }
                    default -> throw entry.error("unknown action");
                });
            }
            if (actions.size() > limit) throw value.error("expanded sequence exceeds " + limit + " actions");
            return List.copyOf(actions);
        }

        private AreaQuery.Selection selection(YamlValue sort, YamlValue where, AreaTarget target) {
            if (sort != null && (sort.string().equals("lowest_hp_ally") && target.hostile()
                    || sort.string().equals("nearest_enemy") && !target.hostile())) throw sort.error("Selector does not match area target");
            if (sort == null && where == null) return AreaQuery.Selection.DEFAULT;
            var order = sort == null ? AreaQuery.Sort.NEAREST : switch (sort.string()) {
                case "nearest", "nearest_enemy" -> AreaQuery.Sort.NEAREST;
                case "farthest" -> AreaQuery.Sort.FARTHEST;
                case "lowestHealth", "lowest_hp_ally" -> AreaQuery.Sort.LOWEST_HEALTH;
                default -> throw sort.error("expected nearest, farthest or lowestHealth");
            };
            Condition predicate = null;
            if (where != null) {
                try {
                    predicate = Condition.compile(where.string(), params);
                } catch (IllegalArgumentException error) {
                    throw where.error(error.getMessage());
                }
                checkStatuses(where, predicate.statuses());
            }
            return new AreaQuery.Selection(order, predicate);
        }

        private Action.Area area(YamlValue body) {
            var fields = body.fields("shape", "at", "target", "limit", "sight", "sort", "where", "effects",
                    "radius", "height", "angle", "width", "depth", "length");
            var anchor = areaAnchor(fields.get("at"), AreaAnchor.TARGET);
            var shape = areaShape(fields, anchor == AreaAnchor.POINT);
            var target = areaTarget(fields.get("target"));
            int limit = fields.get("limit") == null ? 16 : fields.get("limit").integer(1, 64);
            boolean sight = fields.get("sight") == null || fields.get("sight").bool();
            return new Action.Area(shape, anchor, limit, sight, areaEffects(fields.require("effects"), target), target,
                    selection(fields.get("sort"), fields.get("where"), target));
        }

        private Action.Zone zone(YamlValue body) {
            var fields = body.fields("key", "shape", "at", "target", "limit", "sight", "sort", "where", "duration", "interval", "fx",
                    "radius", "height", "width", "depth", "onEnter", "onPulse", "onExit", "onExpire", "onResolve");
            String key = fields.get("key") == null ? null : identifier(fields.get("key"));
            var volume = areaShape(fields, true);
            var anchor = areaAnchor(fields.get("at"), AreaAnchor.CASTER);
            var target = areaTarget(fields.get("target"));
            int limit = fields.get("limit") == null ? 16 : fields.get("limit").integer(1, 64);
            boolean sight = fields.get("sight") == null || fields.get("sight").bool();
            int duration = ticks(fields.require("duration"), 1);
            int interval = ticks(fields.require("interval"), 1);
            var enter = areaEffects(fields.get("onEnter"), target);
            var pulse = areaEffects(fields.get("onPulse"), target);
            var exit = areaEffects(fields.get("onExit"), target);
            var expire = areaEffects(fields.get("onExpire"), target);
            ZoneSpec.Resolution resolution = null;
            if (fields.get("onResolve") != null) {
                var resolve = fields.get("onResolve").fields("min", "members", "otherwise");
                resolution = new ZoneSpec.Resolution(resolve.require("min").integer(1, limit),
                        areaEffects(resolve.require("members"), target),
                        resolve.get("otherwise") == null ? null : area(resolve.get("otherwise")));
            }
            if (resolution == null && enter.isEmpty() && pulse.isEmpty() && exit.isEmpty() && expire.isEmpty())
                throw body.error("expected at least one of onEnter, onPulse, onExit or onExpire");
            return new Action.Zone(new ZoneSpec(volume, anchor, limit, sight, duration, interval,
                    enter, pulse, exit, expire, key, target, zoneFx(fields.get("fx"), anchor), resolution,
                    selection(fields.get("sort"), fields.get("where"), target)));
        }

        private static AreaAnchor areaAnchor(YamlValue value, AreaAnchor fallback) {
            if (value == null) return fallback;
            return switch (value.string()) {
                case "caster" -> AreaAnchor.CASTER;
                case "target" -> AreaAnchor.TARGET;
                case "point" -> AreaAnchor.POINT;
                default -> throw value.error("expected caster, target or point");
            };
        }

        private static AreaTarget areaTarget(YamlValue value) {
            if (value == null) return AreaTarget.ENEMIES;
            return switch (value.string()) {
                case "enemies" -> AreaTarget.ENEMIES;
                case "mob_players" -> AreaTarget.MOB_PLAYERS;
                case "allies" -> AreaTarget.ALLIES;
                case "party" -> AreaTarget.PARTY;
                default -> throw value.error("expected enemies, mob_players, allies or party");
            };
        }

        private List<Action> areaEffects(YamlValue effects, AreaTarget target) {
            if (effects == null) return List.of();
            var compiled = actions(effects, Scope.IMMEDIATE);
            try {
                target.validate(compiled);
            } catch (IllegalArgumentException error) {
                throw effects.error(error.getMessage());
            }
            return compiled;
        }

        private Action.Projectile projectile(YamlValue body) {
            var fields = body.fields("speed", "range", "lifetime", "turnRate", "radius", "pierce", "yaw", "pitch", "onHit", "target",
                    "locator", "hitGroup", "flightFx", "arcHeight", "aimHeight", "impactBlocks", "carry");
            var spec = new ProjectileSpec(
                    bounded(fields.require("speed"), 1280, false),
                    distance(fields.require("range")),
                    fields.get("lifetime") == null ? 60 : ticks(fields.get("lifetime"), 1),
                    fields.get("turnRate") == null ? 0 : bounded(fields.get("turnRate"), 180, true),
                    fields.get("radius") == null ? 0.2 : bounded(fields.get("radius"), 4, true),
                    fields.get("pierce") == null ? 0 : fields.get("pierce").integer(0, 16),
                    fields.get("arcHeight") == null ? 0 : bounded(fields.get("arcHeight"), 16, true),
                    fields.get("impactBlocks") != null && fields.get("impactBlocks").bool());
            double yaw = offset(fields.get("yaw"), 180);
            double pitch = offset(fields.get("pitch"), 90);
            if (fields.get("target") != null && !fields.get("target").string().equals("mob_players"))
                throw fields.get("target").error("expected mob_players");
            return new Action.Projectile(spec, actions(fields.require("onHit"), Scope.IMPACT), yaw, pitch, fields.get("target") != null,
                    fields.get("locator") == null ? null : fields.get("locator").string(),
                    fields.get("hitGroup") == null ? null : identifier(fields.get("hitGroup")),
                    fields.get("flightFx") == null ? null : ordinaryFx(fields.get("flightFx"), Action.Fx.Anchor.CASTER),
                    fields.get("aimHeight") == null ? 0 : bounded(fields.get("aimHeight"), 8, true),
                    fields.get("carry") != null && fields.get("carry").bool());
        }

        private Action.Damage hit(YamlValue body) {
            if (!body.isMapping()) return new Action.Damage(formula(body, params), "physical");
            var fields = body.fields("amount", "type", "lifeSteal", "onDamage");
            var type = fields.get("type");
            var steal = fields.get("lifeSteal");
            var follow = fields.get("onDamage");
            return new Action.Damage(formula(fields.require("amount"), params), type == null ? "physical" : identifier(type),
                    steal == null ? 0 : bounded(steal, 1, true),
                    follow == null ? List.of() : actions(follow, Scope.IMMEDIATE));
        }
    }

    private Action.Fx zoneFx(YamlValue value, AreaAnchor anchor) {
        if (value == null) return null;
        String id = identifier(value);
        if (Action.Fx.instant(id))
            throw value.error("expected tickstage:boundary or a Studio effect");
        var at = switch (anchor) {
            case CASTER -> Action.Fx.Anchor.CASTER;
            case TARGET -> Action.Fx.Anchor.TARGET;
            case POINT -> Action.Fx.Anchor.POINT;
        };
        return new Action.Fx(id, at, id.equals(Action.Fx.BOUNDARY) ? null : assets.apply(id));
    }

    private Action.Fx fx(YamlValue body, Action.Fx.Anchor fallback) {
        if (body.isString()) return ordinaryFx(body, fallback);
        var fields = body.fields("id", "at", "locator");
        var at = fields.get("at");
        var anchor = at == null ? fallback : switch (at.string()) {
            case "caster" -> Action.Fx.Anchor.CASTER;
            case "target" -> Action.Fx.Anchor.TARGET;
            case "origin" -> Action.Fx.Anchor.ORIGIN;
            case "point" -> Action.Fx.Anchor.POINT;
            default -> throw at.error("expected caster, target, origin or point");
        };
        var effect = ordinaryFx(fields.require("id"), anchor);
        return fields.get("locator") == null ? effect
                : new Action.Fx(effect.id(), anchor, effect.asset(), fields.get("locator").string());
    }

    private Action.Fx ordinaryFx(YamlValue value, Action.Fx.Anchor anchor) {
        String id = identifier(value);
        if (id.equals(Action.Fx.BOUNDARY)) throw value.error("tickstage:boundary is only allowed in zone.fx");
        return new Action.Fx(id, anchor, assets.apply(id));
    }

    private static Action.EndZone endZone(YamlValue body) {
        if (!body.isMapping()) return new Action.EndZone(identifier(body), false);
        var fields = body.fields("key", "expire");
        return new Action.EndZone(identifier(fields.require("key")),
                fields.get("expire") != null && fields.get("expire").bool());
    }

    private static Action.Motion motion(YamlValue body, MotionSpec.Kind kind) {
        YamlValue distance = body;
        int duration = 4;
        var easing = MotionSpec.Easing.LINEAR;
        if (body.isMapping()) {
            var fields = body.fields("distance", "duration", "easing");
            distance = fields.require("distance");
            var time = fields.get("duration");
            if (time != null) {
                duration = ticks(time, 1);
                if (duration > 200) throw time.error("motion duration exceeds 200 ticks");
            }
            var curve = fields.get("easing");
            if (curve != null) {
                easing = switch (curve.string()) {
                    case "linear" -> MotionSpec.Easing.LINEAR;
                    case "easeIn" -> MotionSpec.Easing.EASE_IN;
                    case "easeOut" -> MotionSpec.Easing.EASE_OUT;
                    case "easeInOut" -> MotionSpec.Easing.EASE_IN_OUT;
                    default -> throw curve.error("expected linear, easeIn, easeOut or easeInOut");
                };
            }
        }
        return new Action.Motion(new MotionSpec(kind, bounded(distance, 32, false), duration, easing));
    }

    private static AreaShape areaShape(YamlValue.Fields fields, boolean volumeOnly) {
        var shape = fields.get("shape");
        String name = shape == null ? "sphere" : shape.string();
        if (volumeOnly && !List.of("sphere", "cylinder", "box").contains(name))
            throw shape.error("expected sphere, cylinder or box");
        var unused = new LinkedHashMap<>(fields.values());
        unused.keySet().retainAll(List.of("radius", "height", "width", "depth", "length", "angle"));
        class Dimensions {
            double get(String key) {
                unused.remove(key);
                return bounded(fields.require(key), key.equals("angle") ? 360 : 64, false);
            }
        }
        var dimensions = new Dimensions();
        AreaShape result = switch (name) {
            case "sphere" -> new AreaShape.Sphere(dimensions.get("radius"));
            case "cylinder" -> new AreaShape.Cylinder(dimensions.get("radius"), dimensions.get("height"));
            case "sector" -> new AreaShape.Sector(dimensions.get("radius"), dimensions.get("height"),
                    dimensions.get("angle"));
            case "box" -> new AreaShape.Box(dimensions.get("width"), dimensions.get("height"),
                    dimensions.get("depth"));
            case "cone" -> new AreaShape.Cone(dimensions.get("length"), dimensions.get("radius"));
            case "capsule" -> new AreaShape.Capsule(dimensions.get("length"), dimensions.get("radius"));
            default -> throw shape.error("unknown area shape: " + name);
        };
        if (!unused.isEmpty()) throw unused.firstEntry().getValue().error("unexpected dimension for " + name);
        return result;
    }

    private Action.Extension extension(YamlValue body, Map<String, Formula.Argument> params) {
        var fields = body.fields("id", "args", "options");
        var name = fields.require("id");
        String id = identifier(name);
        if (!id.contains(":")) throw name.error("expected namespaced extension id");

        var args = extensionFields(fields.get("args"));
        var options = extensionFields(fields.get("options"));
        if (args.size() + options.size() > 16)
            throw body.error("expected at most 16 extension arguments and options combined");
        Map<String, Formula> formulas = new LinkedHashMap<>();
        Map<String, String> strings = new LinkedHashMap<>();
        args.forEach((key, value) -> formulas.put(key, formula(value, params)));
        options.forEach((key, value) -> {
            if (args.containsKey(key)) throw value.error("duplicate extension argument and option name");
            String text = value.string();
            if (text.length() > 128 || text.chars().anyMatch(Character::isISOControl))
                throw value.error("expected at most 128 characters without control characters");
            strings.put(key, text);
        });
        return new Action.Extension(id, formulas, strings);
    }

    private static Map<String, YamlValue> extensionFields(YamlValue value) {
        if (value == null) return Map.of();
        return value.fields(key -> {
            if (identifier(key).contains(":")) throw key.error("expected an identifier without a namespace");
        }).values();
    }

    private static Action.Resource resource(YamlValue body) {
        var fields = body.fields("id", "add", "consume", "target");
        String id = identifier(fields.require("id"));
        var add = fields.get("add");
        var consume = fields.get("consume");
        if ((add == null) == (consume == null)) throw body.error("expected exactly one of add or consume");
        double amount = ResourceCompiler.amount(add != null ? add : consume, false).doubleValue();
        return new Action.Resource(id, add != null ? amount : -amount, self(fields.get("target"), true));
    }

    private static boolean self(YamlValue target, boolean defaultSelf) {
        if (target == null) return defaultSelf;
        return switch (target.string()) {
            case "caster" -> true;
            case "target" -> false;
            default -> throw target.error("expected caster or target");
        };
    }

    private Action status(YamlValue body, boolean remove) {
        YamlValue reference = body;
        boolean self = false;
        int stacks = 1;
        if (body.isMapping()) {
            var fields = remove ? body.fields("id", "target") : body.fields("id", "stacks", "target");
            reference = fields.require("id");
            if (fields.get("stacks") != null) stacks = fields.get("stacks").integer(1, 1024);
            self = self(fields.get("target"), false);
        }
        String id = identifier(reference);
        var definition = statuses.get(id);
        if (definition == null) throw reference.error("unknown status: " + id);
        return remove ? new Action.RemoveStatus(id, self) : new Action.Status(definition, stacks, self);
    }

    private Action.Heal heal(YamlValue body, Map<String, Formula.Argument> params) {
        if (!body.isMapping()) return new Action.Heal(formula(body, params), true);
        var fields = body.fields("amount", "target");
        return new Action.Heal(formula(fields.require("amount"), params), self(fields.get("target"), true));
    }

    static Action.Damage damage(YamlValue body) {
        String type = "physical";
        YamlValue amount = body;
        if (body.isMapping()) {
            var damage = body.fields("amount", "type");
            amount = damage.require("amount");
            if (damage.get("type") != null) type = identifier(damage.get("type"));
        }
        var text = expression(amount);
        try {
            return new Action.Damage(Formula.compile(text), type);
        } catch (IllegalArgumentException invalid) {
            throw amount.error(invalid.getMessage());
        }
    }

    private static Vec3 localVector(YamlValue vector) {
        if (vector == null) return null;
        var v = vector.sequence(3);
        if (v.size() != 3) throw vector.error("Expected [right, up, forward]");
        return new Vec3(offset(v.get(0), 12), offset(v.get(1), 12), offset(v.get(2), 12));
    }

    private static List<PathFrame> motionPath(YamlValue path) {
        if (path == null) return List.of();
        var entries = path.sequence(64);
        if (entries.size() < 2) throw path.error("Expected 2..64 path frames");
        var frames = new ArrayList<PathFrame>();
        for (var entry : entries) {
            var f = entry.fields("tick", "local", "easing", "c1", "c2");
            frames.add(new PathFrame(f.require("tick").integer(0, 72000), localVector(f.require("local")),
                    f.get("easing") == null ? "linear" : f.get("easing").string(),
                    localVector(f.get("c1")), localVector(f.get("c2"))));
        }
        return List.copyOf(frames);
    }

    private static List<FormationStage> stages(YamlValue value) {
        if (value == null) return List.of();
        var stages = new ArrayList<FormationStage>();
        for (var entry : value.sequence(8)) {
            var step = entry.fields("tick", "formation");
            stages.add(new FormationStage(step.require("tick").integer(1, 72000), formation(step.require("formation"))));
        }
        if (stages.isEmpty()) throw value.error("Expected 1..8 formation stages");
        return List.copyOf(stages);
    }

    private static FormationSpec formation(YamlValue value) {
        if (value == null) return null;
        var f = value.fields("columns", "spacing", "rowHeight", "height", "forward", "arc", "duration");
        return new FormationSpec(f.require("columns").integer(1, 64),
                bounded(f.require("spacing"), 3, false), bounded(f.require("rowHeight"), 3, false),
                offset(f.require("height"), 8), offset(f.require("forward"), 6),
                offset(f.require("arc"), 6), f.require("duration").integer(1, 80));
    }

    private static dev.tickstage.skill.core.object.movement.MotionSpec objectMotion(YamlValue value) {
        if (value == null) return null;
        var f = value.fields("radius", "height", "spin", "speed", "range", "collision", "damage", "stagger", "path",
                "formation", "aimTicks", "acceleration", "turn", "tip", "stages");
        try {
            return new dev.tickstage.skill.core.object.movement.MotionSpec(
                    bounded(f.require("radius"), 12, false), offset(f.require("height"), 8),
                    offset(f.require("spin"), 90), bounded(f.require("speed"), 4, false),
                    bounded(f.require("range"), 48, false), bounded(f.require("collision"), 1, true),
                    bounded(f.require("damage"), 10000, true), f.require("stagger").integer(0, 20), motionPath(f.get("path")),
                    formation(f.get("formation")), f.get("aimTicks") == null ? 0 : f.get("aimTicks").integer(0, 40),
                    f.get("acceleration") == null ? 0 : bounded(f.get("acceleration"), 4, true),
                    f.get("turn") == null ? 30 : bounded(f.get("turn"), 180, false),
                    f.get("tip") == null ? 0 : bounded(f.get("tip"), 2, true), stages(f.get("stages")));
        } catch (IllegalArgumentException invalid) {
            throw value.error(invalid.getMessage());
        }
    }

    private static Action.Spawn spawn(YamlValue.Fields fields, List<Action> onDamage) {
        var verbs = new LinkedHashMap<String, String>();
        fields.require("verbs").fields(SkillCompiler::identifier).values()
                .forEach((key, state) -> verbs.put(key, identifier(state)));
        if (verbs.size() > 32) throw fields.require("verbs").error("At most 32 object verbs");
        var spec = new ObjectSpec(identifier(fields.require("group")), ticks(fields.require("lifetime"), 1),
                identifier(fields.require("initial")), verbs, objectMotion(fields.get("motion")), onDamage,
                fields.get("maxTargets") == null ? 1 : fields.get("maxTargets").integer(1, 8),
                fields.get("retarget") != null && fields.get("retarget").bool());
        return new Action.Spawn(spec, fields.require("count").integer(1, 64));
    }

    private static String expression(YamlValue value) {
        return value.isString() ? value.string() : value.decimal();
    }

    private Formula formula(YamlValue amount, Map<String, Formula.Argument> params) {
        var text = expression(amount);
        Formula parsed;
        try {
            parsed = Formula.compileSkill(text, params);
        } catch (IllegalArgumentException invalid) {
            throw amount.error(invalid.getMessage());
        }
        checkStatuses(amount, parsed.statuses());
        return parsed;
    }

    Formula.Argument argument(YamlValue value, Map<String, Formula.Argument> caller, SkillValidation validation) {
        var text = expression(value);
        Formula.Argument argument;
        try {
            argument = new Formula.Argument(text, caller);
            var formula = argument.formula();
            if (validation != null) validation.checkReferences("片段参数", formula.attributes(), formula.resources());
        } catch (IllegalArgumentException invalid) {
            throw value.error(invalid.getMessage());
        }
        checkStatuses(value, argument.formula().statuses());
        return argument;
    }

    private void checkStatuses(YamlValue at, Set<String> ids) {
        for (String id : ids) {
            if (!statuses.containsKey(id)) throw at.error("unknown status: " + id);
        }
    }

    static String identifier(YamlValue value) {
        String id = value.string();
        try {
            Skill.checkId(id);
            return id;
        } catch (IllegalArgumentException e) {
            throw value.error("invalid identifier");
        }
    }

    private static double offset(YamlValue value, int max) {
        if (value == null) return 0;
        BigDecimal degrees = new BigDecimal(value.decimal());
        double number = degrees.doubleValue();
        if (degrees.abs().compareTo(BigDecimal.valueOf(max)) > 0 || (number == 0 && degrees.signum() != 0))
            throw value.error("expected angle in [-" + max + ", " + max + "] degrees");
        return number;
    }

    private static double distance(YamlValue value) {
        return bounded(value, 64, false);
    }

    private static double bounded(YamlValue value, int max, boolean allowZero) {
        BigDecimal decimal = new BigDecimal(value.decimal());
        double number = decimal.doubleValue();
        if (decimal.signum() < 0 || (number == 0 && (!allowZero || decimal.signum() != 0))
                || decimal.compareTo(BigDecimal.valueOf(max)) > 0) {
            throw value.error("expected number in " + (allowZero ? "[" : "(") + "0, " + max + "]");
        }
        return number;
    }

    static int ticks(YamlValue value, int min) {
        String duration = value.string();
        if (duration.length() > 64 || !TIME.matcher(duration).matches()) {
            throw value.error("expected duration such as 5t, 0.5s or 1m");
        }
        int end = duration.length() - 1;
        int scale = switch (duration.charAt(end)) {
            case 's' -> 20;
            case 'm' -> 1200;
            default -> 1;
        };
        BigDecimal ticks = new BigDecimal(duration.substring(0, end)).multiply(BigDecimal.valueOf(scale));
        if (ticks.compareTo(BigDecimal.valueOf(min)) < 0 || ticks.compareTo(BigDecimal.valueOf(72_000)) > 0) {
            throw value.error("expected duration in [" + min + ", 72000] ticks");
        }
        try {
            return ticks.intValueExact();
        } catch (ArithmeticException e) {
            throw value.error("duration must resolve to whole ticks");
        }
    }
}
