package dev.tickstage.skill.compiler;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.Formula;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.status.StatusDefinition;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

public final class SkillCompiler {
    private static final Pattern TIME = Pattern.compile("[0-9]+(?:t|(?:[.][0-9]+)?[sm])");

    private final Map<String, StatusDefinition> statuses;

    public SkillCompiler() {
        this(Map.of());
    }

    public SkillCompiler(Map<String, StatusDefinition> statuses) {
        this.statuses = Map.copyOf(statuses);
        this.statuses.forEach((id, definition) -> {
            if (!id.equals(definition.id())) throw new IllegalArgumentException("Mismatched status id: " + id);
        });
    }

    public Skill compile(String sourceName, String yaml) {
        var root = YamlValue.parse(sourceName, yaml).fields("id", "name", "target", "cast", "cooldown", "release");
        String id = identifier(root.require("id"));
        String name = root.get("name") == null ? id : root.get("name").string();
        if (name.length() > 128) throw root.get("name").error("name exceeds 128 characters");

        double range = 16;
        if (root.get("target") != null) {
            var target = root.get("target").fields("range");
            if (target.get("range") != null) range = distance(target.get("range"));
        }
        int windup = 0;
        boolean interruptible = true;
        if (root.get("cast") != null) {
            var cast = root.get("cast").fields("duration", "interruptible");
            if (cast.get("duration") != null) windup = ticks(cast.get("duration"), 0);
            if (cast.get("interruptible") != null) interruptible = cast.get("interruptible").bool();
        }
        int cooldown = root.get("cooldown") == null ? 0 : ticks(root.get("cooldown"), 0);
        YamlValue release = root.require("release");
        List<Action> actions = actions(release, false);
        try {
            return new Skill(id, name, range, windup, interruptible, cooldown, actions);
        } catch (IllegalArgumentException e) {
            throw release.error(e.getMessage());
        }
    }

    private List<Action> actions(YamlValue value, boolean effectsOnly) {
        var sequence = value.sequence(effectsOnly ? 16 : 64);
        List<Action> actions = new ArrayList<>(sequence.size());
        for (var entry : sequence) {
            var fields = effectsOnly
                    ? entry.fields("damage", "fx", "status", "removeStatus")
                    : entry.fields("damage", "fx", "status", "removeStatus", "delay", "repeat", "chain");
            if (fields.values().size() != 1) throw entry.error("expected exactly one action");
            var action = fields.values().entrySet().iterator().next();
            var body = action.getValue();
            actions.add(switch (action.getKey()) {
                case "damage" -> damage(body);
                case "status" -> status(body, false);
                case "removeStatus" -> status(body, true);
                case "fx" -> new Action.Fx(identifier(body.isString() ? body : body.fields("id").require("id")));
                case "delay" -> new Action.Delay(ticks(body, 1));
                case "repeat" -> {
                    var repeat = body.fields("count", "interval", "effects");
                    yield new Action.Repeat(repeat.require("count").integer(1, 64),
                            ticks(repeat.require("interval"), 1), actions(repeat.require("effects"), true));
                }
                case "chain" -> {
                    var chain = body.fields("maxTargets", "radius", "interval", "effects");
                    yield new Action.Chain(chain.require("maxTargets").integer(1, 16),
                            distance(chain.require("radius")), ticks(chain.require("interval"), 1),
                            actions(chain.require("effects"), true));
                }
                default -> throw entry.error("unknown action");
            });
        }
        return List.copyOf(actions);
    }

    private Action status(YamlValue body, boolean remove) {
        YamlValue reference = body;
        boolean self = false;
        int stacks = 1;
        if (body.isMapping()) {
            var fields = remove ? body.fields("id", "target") : body.fields("id", "stacks", "target");
            reference = fields.require("id");
            if (fields.get("stacks") != null) stacks = fields.get("stacks").integer(1, 1024);
            var target = fields.get("target");
            if (target != null) {
                self = switch (target.string()) {
                    case "caster" -> true;
                    case "target" -> false;
                    default -> throw target.error("expected caster or target");
                };
            }
        }
        String id = identifier(reference);
        var definition = statuses.get(id);
        if (definition == null) throw reference.error("unknown status: " + id);
        return remove ? new Action.RemoveStatus(id, self) : new Action.Status(definition, stacks, self);
    }

    static Action.Damage damage(YamlValue body) {
        String type = "physical";
        YamlValue amount = body;
        if (body.isMapping()) {
            var damage = body.fields("amount", "type");
            amount = damage.require("amount");
            if (damage.get("type") != null) type = identifier(damage.get("type"));
        }
        String expression = amount.isString() ? amount.string() : amount.decimal();
        try {
            return new Action.Damage(Formula.compile(expression), type);
        } catch (IllegalArgumentException e) {
            throw amount.error(e.getMessage());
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

    private static double distance(YamlValue value) {
        BigDecimal distance = new BigDecimal(value.decimal());
        if (distance.doubleValue() <= 0 || distance.compareTo(BigDecimal.valueOf(64)) > 0) {
            throw value.error("expected distance in (0, 64]");
        }
        return distance.doubleValue();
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
