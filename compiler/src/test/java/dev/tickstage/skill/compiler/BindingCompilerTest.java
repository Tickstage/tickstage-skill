package dev.tickstage.skill.compiler;

import dev.tickstage.skill.compiler.BindingCompiler.Binding;
import dev.tickstage.skill.compiler.BindingCompiler.Input;
import dev.tickstage.skill.compiler.BindingCompiler.Operation;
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

    @Test void bufferAcceptsWholeTicksForSkillsAndCombosInBothCompilers() {
        var input = new Input(Trigger.SWAP_HAND, "STICK");
        for (String reference : List.of("skill: arc", "combo: storm:pair")) {
            String head = "- {trigger: swap_hand, material: stick, " + reference + ", cancel: true";
            assertEquals(0, compileBoth(head + "}").get(input).bufferTicks());
            Map.of("1t", 1, "10t", 10, "0.05s", 1, "0.5s", 10, "0.005m", 6).forEach((duration, ticks) -> {
                String yaml = head + ", buffer: " + duration + "}";
                var binding = compileBoth(yaml).get(input);
                assertEquals(ticks, binding.bufferTicks());
                assertTrue(binding.cancel());
                assertEquals(reference.startsWith("combo"), binding.combo());
                assertEquals(binding, new BindingCompiler().compileOffline("bindings.yml", yaml,
                        Set.of("arc"), Set.of("storm:pair")).get(input));
            });
        }
    }

    @Test void rejectsInvalidBuffersAtTheDurationField() {
        String head = "- {trigger: right_click, material: STICK, ";
        for (String duration : List.of("0t", "-1t", "11t", "1.5t", "0.01s", "0.50000000000000001s",
                "0.01m", "5", "null", "true", "{}", "1t, buffer: 2t")) {
            var error = assertThrows(IllegalArgumentException.class,
                    () -> compileBoth(head + "skill: arc, cancel: true, buffer: " + duration + "}"), duration);
            assertTrue(error.getMessage().contains("$[0].buffer:"), error.getMessage());
        }
        for (String fields : List.of("skill: arc", "combo: storm:pair", "skill: arc, cancel: false",
                "combo: storm:pair, cancel: false", "action: interrupt, cancel: true", "action: release, cancel: true")) {
            var error = assertThrows(IllegalArgumentException.class,
                    () -> compileBoth(head + fields + ", buffer: 1t}"), fields);
            assertTrue(error.getMessage().contains("$[0].buffer:"), error.getMessage());
            assertTrue(error.getMessage().contains(fields.startsWith("action") ? "skill or combo" : "cancel: true"));
        }
    }

    @Test void bindingConstructorsPreserveLegacyDefaultsAndEnforceBufferInvariants() {
        assertEquals(new Binding("arc", false, Operation.SKILL, 0), new Binding("arc", false));
        assertEquals(new Binding("storm:pair", true, Operation.COMBO, 0), new Binding("storm:pair", true, true));
        assertEquals(new Binding(null, true, Operation.RELEASE, 0), new Binding(null, true, Operation.RELEASE));
        assertThrows(IllegalArgumentException.class, () -> new Binding("arc", true, Operation.SKILL, -1));
        assertThrows(IllegalArgumentException.class, () -> new Binding("arc", true, Operation.SKILL, 11));
        assertThrows(IllegalArgumentException.class, () -> new Binding("arc", false, Operation.SKILL, 1));
        assertThrows(IllegalArgumentException.class, () -> new Binding(null, true, Operation.INTERRUPT, 1));
        assertThrows(IllegalArgumentException.class, () -> new Binding(null, true, Operation.RELEASE, 1));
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
