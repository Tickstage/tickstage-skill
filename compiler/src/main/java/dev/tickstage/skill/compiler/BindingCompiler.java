package dev.tickstage.skill.compiler;

import dev.tickstage.skill.core.RecoveryBuffer;
import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.nodes.Tag;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** Compiles controls independently from skill definitions and the server API. */
public final class BindingCompiler {
    private static final Pattern MATERIAL = Pattern.compile("[A-Za-z][A-Za-z0-9_]*");

    public enum Trigger { RIGHT_CLICK, LEFT_CLICK, SNEAK_RIGHT_CLICK, SNEAK_LEFT_CLICK, SWAP_HAND }
    public record Input(Trigger trigger, String material, String classId) {
        public Input(Trigger trigger, String material) { this(trigger, material, null); }
    }
    public enum Operation { SKILL, COMBO, RELEASE, INTERRUPT }
    /** Only SKILL and COMBO have an ID. Other operations target the current cast. */
    public record Binding(String skill, boolean cancel, Operation operation, int bufferTicks) {
        public Binding {
            if (bufferTicks < 0 || bufferTicks > RecoveryBuffer.MAX_TICKS) throw new IllegalArgumentException("buffer must be 1.." + RecoveryBuffer.MAX_TICKS + " ticks when set");
            if (bufferTicks > 0 && operation != Operation.SKILL && operation != Operation.COMBO)
                throw new IllegalArgumentException("buffer is only allowed for skill or combo");
            if (bufferTicks > 0 && !cancel) throw new IllegalArgumentException("buffer requires cancel: true");
        }

        public Binding(String skill, boolean cancel, Operation operation) { this(skill, cancel, operation, 0); }
        public Binding(String skill, boolean cancel) { this(skill, cancel, Operation.SKILL); }
        public Binding(String skill, boolean cancel, boolean combo) {
            this(skill, cancel, combo ? Operation.COMBO : Operation.SKILL);
        }
        public boolean combo() { return operation == Operation.COMBO; }
    }

    public Map<Input, Binding> compile(String source, String yaml, Set<String> skills, Set<String> materials) {
        return compile(source, yaml, skills, materials, Set.of());
    }

    public Map<Input, Binding> compile(String source, String yaml, Set<String> skills, Set<String> materials,
                                       Set<String> combos) {
        return compile(source, yaml, skills, materials::contains, combos);
    }

    /** Offline checks validate material names syntactically. Paper supplies the actual item registry. */
    public Map<Input, Binding> compileOffline(String source, String yaml, Set<String> skills, Set<String> combos) {
        return compile(source, yaml, skills, ignored -> true, combos);
    }

    private Map<Input, Binding> compile(String source, String yaml, Set<String> skills, Predicate<String> materialExists,
                                        Set<String> combos) {
        var root = YamlValue.parse(source, yaml);
        if (root.node() instanceof SequenceNode list && Tag.SEQ.equals(list.getTag()) && list.getValue().isEmpty())
            return Map.of();

        var result = new HashMap<Input, Binding>();
        for (var entry : root.sequence(256)) {
            var fields = entry.fields("trigger", "material", "skill", "combo", "action", "cancel", "buffer", "class");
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
            String raw = item.string();
            if (!MATERIAL.matcher(raw).matches() || raw.endsWith("_") || raw.contains("__"))
                throw item.error("invalid item material name: " + raw);
            String material = raw.toUpperCase(Locale.ROOT);
            if (!materialExists.test(material)) throw item.error("unknown item material: " + material);
            boolean combo = fields.get("combo") != null;
            var action = fields.get("action");
            int choices = (combo ? 1 : 0) + (fields.get("skill") == null ? 0 : 1) + (action == null ? 0 : 1);
            if (choices != 1) throw entry.error("expected exactly one of skill, combo or action");
            String id = null;
            Operation operation;
            if (action != null) {
                operation = switch (action.string()) {
                    case "release" -> Operation.RELEASE;
                    case "interrupt" -> Operation.INTERRUPT;
                    default -> throw action.error("expected release or interrupt");
                };
            } else {
                operation = combo ? Operation.COMBO : Operation.SKILL;
                String kind = combo ? "combo" : "skill";
                var reference = fields.require(kind);
                id = SkillCompiler.identifier(reference);
                if (!(combo ? combos : skills).contains(id)) throw reference.error("unknown " + kind + ": " + id);
            }
            boolean cancel = fields.get("cancel") != null && fields.get("cancel").bool();
            var selected = fields.get("class");
            String classId = selected == null ? null : SkillCompiler.identifier(selected);
            var input = new Input(type, material, classId);
            if (result.putIfAbsent(input, binding(id, cancel, operation, fields.get("buffer"))) != null)
                throw entry.error("duplicate binding: " + trigger.string() + " " + material
                        + (classId == null ? "" : " for class " + classId));
        }
        return Map.copyOf(result);
    }

    private static Binding binding(String id, boolean cancel, Operation operation, YamlValue buffer) {
        if (buffer == null) return new Binding(id, cancel, operation);
        int ticks = SkillCompiler.ticks(buffer, 1);
        try {
            return new Binding(id, cancel, operation, ticks);
        } catch (IllegalArgumentException error) {
            throw buffer.error(error.getMessage());
        }
    }
}
