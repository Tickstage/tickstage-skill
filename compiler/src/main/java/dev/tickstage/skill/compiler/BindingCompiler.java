package dev.tickstage.skill.compiler;

import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.nodes.Tag;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Compiles controls independently from skill definitions and the server API. */
public final class BindingCompiler {
    public enum Trigger { RIGHT_CLICK, LEFT_CLICK, SNEAK_RIGHT_CLICK, SNEAK_LEFT_CLICK, SWAP_HAND }
    public record Input(Trigger trigger, String material) {}
    /** The skill accessor holds the referenced id for both skill and combo bindings. */
    public record Binding(String skill, boolean cancel, boolean combo) {
        public Binding(String skill, boolean cancel) { this(skill, cancel, false); }
    }

    public Map<Input, Binding> compile(String source, String yaml, Set<String> skills, Set<String> materials) {
        return compile(source, yaml, skills, materials, Set.of());
    }

    public Map<Input, Binding> compile(String source, String yaml, Set<String> skills, Set<String> materials,
                                       Set<String> combos) {
        var root = YamlValue.parse(source, yaml);
        if (root.node() instanceof SequenceNode list && Tag.SEQ.equals(list.getTag()) && list.getValue().isEmpty())
            return Map.of();

        var result = new HashMap<Input, Binding>();
        for (var entry : root.sequence(256)) {
            var fields = entry.fields("trigger", "material", "skill", "combo", "cancel");
            var trigger = fields.require("trigger");
            Trigger type = switch (trigger.string()) {
                case "right_click" -> Trigger.RIGHT_CLICK;
                case "left_click" -> Trigger.LEFT_CLICK;
                case "sneak_right_click" -> Trigger.SNEAK_RIGHT_CLICK;
                case "sneak_left_click" -> Trigger.SNEAK_LEFT_CLICK;
                case "swap_hand" -> Trigger.SWAP_HAND;
                default -> throw trigger.error("unknown input trigger");
            };
            var item = fields.require("material");
            String material = item.string().toUpperCase(Locale.ROOT);
            if (!materials.contains(material)) throw item.error("unknown item material: " + material);
            boolean combo = fields.get("combo") != null;
            if (combo == (fields.get("skill") != null))
                throw entry.error("expected exactly one of skill or combo");
            String kind = combo ? "combo" : "skill";
            var reference = fields.require(kind);
            String id = SkillCompiler.identifier(reference);
            if (!(combo ? combos : skills).contains(id)) throw reference.error("unknown " + kind + ": " + id);
            boolean cancel = fields.get("cancel") != null && fields.get("cancel").bool();
            var input = new Input(type, material);
            if (result.putIfAbsent(input, new Binding(id, cancel, combo)) != null)
                throw entry.error("duplicate binding: " + trigger.string() + " " + material);
        }
        return Map.copyOf(result);
    }
}
