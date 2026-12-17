package dev.tickstage.skill.compiler;

import dev.tickstage.skill.compiler.BindingCompiler.Binding;
import dev.tickstage.skill.compiler.BindingCompiler.Input;
import dev.tickstage.skill.compiler.BindingCompiler.Trigger;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class BindingCompilerTest {
    private Map<Input, Binding> compile(String yaml) {
        return new BindingCompiler().compile("bindings.yml", yaml, Set.of("arc", "storm:fire"),
                Set.of("BLAZE_ROD", "STICK"));
    }

    @Test void emptyConfigurationAndSeparateMainHandInputs() {
        assertTrue(compile("[]").isEmpty());
        var bindings = compile("""
                - {trigger: right_click, material: blaze_rod, skill: arc}
                - {trigger: right_click, material: STICK, skill: storm:fire, cancel: true}
                - {trigger: left_click, material: STICK, skill: arc}
                - {trigger: sneak_right_click, material: STICK, skill: arc}
                - {trigger: sneak_left_click, material: STICK, skill: arc}
                - {trigger: swap_hand, material: STICK, skill: arc}
                """);
        assertEquals(6, bindings.size());
        assertEquals(new Binding("arc", false), bindings.get(new Input(Trigger.RIGHT_CLICK, "BLAZE_ROD")));
        assertEquals(new Binding("storm:fire", true), bindings.get(new Input(Trigger.RIGHT_CLICK, "STICK")));
        for (Trigger trigger : Trigger.values()) assertTrue(bindings.containsKey(new Input(trigger, "STICK")));
        assertThrows(UnsupportedOperationException.class, bindings::clear);
    }

    @Test void normalizedMaterialCannotShadowAnExistingBinding() {
        var error = assertThrows(IllegalArgumentException.class, () -> compile("""
                - {trigger: right_click, material: STICK, skill: arc}
                - {trigger: right_click, material: stick, skill: storm:fire, cancel: true}
                """));
        assertTrue(error.getMessage().contains("bindings.yml:2:3 $[1]"));
        assertTrue(error.getMessage().contains("duplicate binding"));
    }

    @Test void rejectsInvalidReferencesTypesAndKeysAtSource() {
        String valid = "- {trigger: right_click, material: STICK, skill: arc, cancel: false}";
        Map.of("right_click", "trigger", "STICK", "material", "arc", "skill", "false", "cancel",
                "cancel", "typo").forEach((original, path) -> {
            String replacement = original.equals("false") ? "'true'" : "typo";
            var error = assertThrows(IllegalArgumentException.class, () -> compile(valid.replace(original, replacement)));
            assertTrue(error.getMessage().contains("$[0]." + path), error.getMessage());
        });
        assertThrows(IllegalArgumentException.class, () -> compile(valid.replace("material: STICK,", "")));
        assertThrows(IllegalArgumentException.class, () -> compile(valid.replace("cancel:", "skill: arc, cancel:")));
        assertThrows(IllegalArgumentException.class, () -> compile("!!set []"));
        assertThrows(IllegalArgumentException.class, () -> compile("&alias []"));
        assertThrows(IllegalArgumentException.class, () -> compile("{}"));
        assertThrows(IllegalArgumentException.class, () -> compile((valid + "\n").repeat(257)));
    }

    private Map<Input, Binding> compileBoth(String yaml) {
        return new BindingCompiler().compile("inputs.yml", yaml, Set.of("arc"), Set.of("STICK"), Set.of("storm:pair"));
    }

    @Test void comboUsesItsOwnRegistryAndSharesInputUniquenessWithSkills() {
        String combo = "- {trigger: right_click, material: stick, combo: storm:pair, cancel: true}";
        assertEquals(new Binding("storm:pair", true, true), compileBoth(combo).get(new Input(Trigger.RIGHT_CLICK, "STICK")));
        assertFalse(new Binding("arc", false).combo());
        var error = assertThrows(IllegalArgumentException.class, () ->
                compileBoth(combo + "\n- {trigger: right_click, material: STICK, skill: arc}"));
        assertTrue(error.getMessage().contains("$[1]: duplicate binding"));
        assertThrows(IllegalArgumentException.class, () -> compile(combo));
    }

    @Test void releaseAndInterruptDoNotResolveASkillOrCombo() {
        String start = "- {trigger: swap_hand, material: STICK, action: ";
        for (var op : List.of(BindingCompiler.Operation.RELEASE, BindingCompiler.Operation.INTERRUPT)) {
            var result = compileBoth(start + op.name().toLowerCase(java.util.Locale.ROOT) + ", cancel: true}");
            assertEquals(new Binding(null, true, op), result.get(new Input(Trigger.SWAP_HAND, "STICK")));
        }
        for (String invalid : List.of("stop", "null", "interrupt, skill: arc", "release, combo: storm:pair")) {
            assertThrows(IllegalArgumentException.class, () -> compileBoth(start + invalid + "}"));
        }
    }

    @Test void referencesAreExclusiveAndTyped() {
        String head = "- {trigger: swap_hand, material: STICK, ";
        Map.of("cancel: false", "$[0]: expected exactly one of skill, combo or action",
                "skill: arc, combo: storm:pair", "$[0]: expected exactly one of skill, combo or action",
                "combo: arc", "$[0].combo: unknown combo: arc",
                "skill: storm:pair", "$[0].skill: unknown skill: storm:pair",
                "combo: false", "$[0].combo: expected string",
                "combo: storm:pair, combo: storm:pair", "$[0].combo: duplicate field")
                .forEach((fields, reason) -> {
                    var error = assertThrows(IllegalArgumentException.class, () -> compileBoth(head + fields + "}"));
                    assertTrue(error.getMessage().contains(reason), error.getMessage());
                });
    }

    @Test void offlineChecksSyntaxButPaperStillRejectsMissingItems() {
        var compiler = new BindingCompiler();
        String template = "- {trigger: right_click, material: '%s', skill: arc}";
        String future = template.formatted("future_item_2");
        var result = compiler.compileOffline("bindings.yml", future, Set.of("arc"), Set.of());
        assertTrue(result.containsKey(new Input(Trigger.RIGHT_CLICK, "FUTURE_ITEM_2")));
        assertThrows(IllegalArgumentException.class, () -> compile(future));
        for (var item : new String[]{"bad-key", "bad key", "minecraft:stick", "_prefix", "0x", "bad__key", "tail_", "ß"}) {
            var error = assertThrows(IllegalArgumentException.class, () -> compiler.compileOffline(
                    "bindings.yml", template.formatted(item), Set.of("arc"), Set.of()));
            assertTrue(error.getMessage().contains("$[0].material"), error.getMessage());
        }
        assertThrows(IllegalArgumentException.class, () -> compiler.compileOffline("bindings.yml",
                future + "\n" + template.formatted("FUTURE_ITEM_2"), Set.of("arc"), Set.of()));
    }
}
