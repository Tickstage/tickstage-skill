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
    public record Binding(String skill, boolean cancel) {}

    public Map<Input, Binding> compile(String source, String yaml, Set<String> skills, Set<String> materials) {
        var root = YamlValue.parse(source, yaml);
        if (root.node() instanceof SequenceNode list && Tag.SEQ.equals(list.getTag()) && list.getValue().isEmpty())
            return Map.of();

        var result = new HashMap<Input, Binding>();
        for (var entry : root.sequence(256)) {
            var fields = entry.fields("trigger", "material", "skill", "cancel");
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
            var reference = fields.require("skill");
            String skill = SkillCompiler.identifier(reference);
            if (!skills.contains(skill)) throw reference.error("unknown skill: " + skill);
            boolean cancel = fields.get("cancel") != null && fields.get("cancel").bool();
            var input = new Input(type, material);
            if (result.putIfAbsent(input, new Binding(skill, cancel)) != null)
                throw entry.error("duplicate binding: " + trigger.string() + " " + material);
        }
        return Map.copyOf(result);
    }
}
