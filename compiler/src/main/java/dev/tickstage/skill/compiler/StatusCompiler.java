package dev.tickstage.skill.compiler;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.combat.Modifier;
import dev.tickstage.skill.core.status.StatusDefinition;
import dev.tickstage.skill.core.status.StatusDefinition.Refresh;

import java.math.BigDecimal;
import dev.tickstage.skill.core.control.Control;
import java.util.EnumSet;
import java.util.ArrayList;

import static dev.tickstage.skill.compiler.SkillCompiler.damage;
import static dev.tickstage.skill.compiler.SkillCompiler.identifier;
import static dev.tickstage.skill.compiler.SkillCompiler.ticks;

public final class StatusCompiler {
    public StatusDefinition compile(String sourceName, String yaml) {
        var root = YamlValue.parse(sourceName, yaml).fields(
                "id", "duration", "maxStacks", "refresh", "modifiers", "pulse", "onFull", "controls");
        String id = identifier(root.require("id"));
        int duration = ticks(root.require("duration"), 1);
        int maxStacks = root.get("maxStacks") == null ? 1 : root.get("maxStacks").integer(1, 1024);
        var refresh = root.get("refresh");
        Refresh policy = refresh == null ? Refresh.RESET : switch (refresh.string()) {
            case "reset" -> Refresh.RESET;
            case "extend" -> Refresh.EXTEND;
            case "keep" -> Refresh.KEEP;
            default -> throw refresh.error("expected reset, extend or keep");
        };
        var modifiers = new ArrayList<Modifier>();
        if (root.get("modifiers") != null) {
            for (var entry : root.get("modifiers").sequence(64)) {
                modifiers.add(modifier(entry));
            }
        }
        int interval = 0;
        Action.Damage periodic = null;
        if (root.get("pulse") != null) {
            var pulse = root.get("pulse").fields("interval", "damage");
            interval = ticks(pulse.require("interval"), 1);
            periodic = damage(pulse.require("damage"));
        }
        Action.Damage onFull = null;
        if (root.get("onFull") != null) {
            onFull = damage(root.get("onFull").fields("damage").require("damage"));
        }
        var controls = EnumSet.noneOf(Control.class);
        if (root.get("controls") != null) {
            for (var item : root.get("controls").sequence(Control.values().length)) {
                var control = switch (item.string()) {
                    case "stun" -> Control.STUN;
                    case "silence" -> Control.SILENCE;
                    case "root" -> Control.ROOT;
                    case "block_projectiles" -> Control.BLOCK_PROJECTILES;
                    case "reflect_projectiles" -> Control.REFLECT_PROJECTILES;
                    default -> throw item.error("expected stun, silence or root");
                };
                if (!controls.add(control)) throw item.error("duplicate control");
            }
        }
        return new StatusDefinition(id, duration, maxStacks, policy, modifiers, interval, periodic, onFull, controls);
    }

    private static Modifier modifier(YamlValue entry) {
        var fields = entry.fields("attribute", "add", "multiplier");
        String attribute = identifier(fields.require("attribute"));
        var add = fields.get("add");
        var multiplier = fields.get("multiplier");
        if (add == null && multiplier == null) throw entry.error("expected add or multiplier");
        double factor = multiplier == null ? 1 : number(multiplier);
        if (factor < 0) throw multiplier.error("expected non-negative multiplier");
        return new Modifier(attribute, add == null ? 0 : number(add), factor);
    }

    private static double number(YamlValue value) {
        var decimal = new BigDecimal(value.decimal());
        double number = decimal.doubleValue();
        if (!Double.isFinite(number) || (number == 0 && decimal.signum() != 0))
            throw value.error("number outside supported range");
        return number;
    }
}
