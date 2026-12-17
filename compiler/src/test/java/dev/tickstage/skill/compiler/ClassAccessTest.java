package dev.tickstage.skill.compiler;

import dev.tickstage.skill.compiler.BindingCompiler.Input;
import dev.tickstage.skill.compiler.BindingCompiler.Operation;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.combo.Combo;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static dev.tickstage.skill.compiler.BindingCompiler.Trigger.RIGHT_CLICK;
import static org.junit.jupiter.api.Assertions.*;

class ClassAccessTest {
    private static Skill skill(String id, String options) {
        return new SkillCompiler().compile(id + ".yml", "id: " + id + "\n" + options + "\nrelease: [{heal: 1}]");
    }

    private final Map<String, Skill> skills = Map.of(
            "open", skill("open", ""),
            "spark", skill("spark", "classes: [mage, guild:blade]"),
            "strike", skill("strike", "classes: [guild:blade, scout]"),
            "scorch", skill("scorch", "classes: [mage, scout]"));

    private Combo combo(String id, String steps) {
        return new ComboCompiler().compile(id + ".yml", "id: " + id + "\nsteps: [" + steps + "]", skills.keySet());
    }

    private final Map<String, Combo> combos = Map.of(
            "pair", combo("pair", "{skill: open}, {skill: spark}, {skill: strike}, {skill: open}"),
            "free", combo("free", "{skill: open}, {skill: open}"));

    @Test void classesRequireANonemptyUniqueSequenceOfIdentifiers() {
        assertTrue(skills.get("open").classes().isEmpty());
        assertEquals(Set.of("mage", "guild:blade"), skills.get("spark").classes());
        for (String invalid : List.of("null", "[]", "{}", "mage", "[Mage]", "[true]", "[bad:id:again]",
                "[mage, mage]", "[mage]\nclasses: [scout]")) {
            var error = assertThrows(IllegalArgumentException.class, () -> skill("bad", "classes: " + invalid));
            assertTrue(error.getMessage().contains("$.classes"), error.getMessage());
            if (invalid.equals("[mage, mage]")) assertTrue(error.getMessage().contains("$.classes[1]: duplicate class"));
        }
    }

    @Test void sharedStepsDoNotNarrowTheIntersectionAndUnknownReferencesFailClosed() {
        var registry = new HashMap<>(skills);
        var sequences = new HashMap<>(combos);
        var access = ClassAccess.link(registry, sequences);
        registry.clear();
        sequences.clear();
        assertEquals(Set.of("guild:blade", "mage", "scout"), access.ids());
        assertThrows(UnsupportedOperationException.class, access.ids()::clear);
        assertTrue(access.allowsSkill("mage", "spark"));
        assertFalse(access.allowsSkill("scout", "spark"));
        assertTrue(access.allowsCombo("guild:blade", "pair"));
        for (String id : new String[]{null, "mage", "scout", "unknown"}) {
            assertTrue(access.allowsSkill(id, "open"));
            assertTrue(access.allowsCombo(id, "free"));
            assertFalse(access.allowsCombo(id, "pair"));
            assertFalse(access.allowsSkill(id, "unknown"));
            assertFalse(access.allowsCombo(id, "unknown"));
        }
        assertFalse(access.allowsSkill(null, "spark"));
        assertFalse(access.allowsSkill("mage", null));
        assertFalse(access.allowsCombo("mage", null));
        assertTrue(ClassAccess.link(Map.of("open", skills.get("open")), Map.of()).ids().isEmpty());
    }

    @Test void resourcesAreVisibleAcrossAllUsingClassesAndSharedOrStandaloneResourcesRemainVisible() {
        var first = skill("one", "classes: [mage, fire]\ncost: {mana: 5, heat: 2}");
        var second = skill("two", "classes: [knight]\ncost: {heat: 1}");
        var shared = skill("third", "cost: {mana: 1}");
        var access = ClassAccess.link(Map.of("one", first, "two", second, "third", shared), Map.of());
        assertTrue(access.showsResource("knight", "heat"));
        assertTrue(access.showsResource("fire", "heat"));
        assertTrue(access.showsResource("mage", "heat"));
        assertFalse(access.showsResource("other", "heat"));
        assertFalse(access.showsResource(null, "heat"));
        assertTrue(access.showsResource(null, "mana"));
        assertTrue(access.showsResource("other", "mana"));
        assertTrue(access.showsResource(null, "stamina"));
    }

    @Test void pairwiseOverlapIsInsufficientForAWholeCombo() {
        var sequence = combo("impossible", "{skill: spark}, {skill: strike}, {skill: scorch}");
        var conflict = assertThrows(IllegalArgumentException.class,
                () -> ClassAccess.link(skills, Map.of(sequence.id(), sequence)));
        assertTrue(conflict.getMessage().contains("impossible") && conflict.getMessage().contains("scorch"));
        assertThrows(IllegalArgumentException.class, () -> ClassAccess.link(Map.of(), combos));
    }

    @Test void classBindingsShareTheInputWithOtherClassesAndAPublicFallback() {
        String source = """
                - {trigger: right_click, material: stick, skill: strike}
                - {trigger: right_click, material: STICK, class: mage, skill: spark}
                - {trigger: right_click, material: STICK, class: guild:blade, combo: pair, cancel: true, buffer: 4t}
                - {trigger: right_click, material: STICK, class: scout, action: release}
                """;
        var compiler = new BindingCompiler();
        var bindings = compiler.compile("bindings.yml", source, skills.keySet(), Set.of("STICK"), combos.keySet());
        assertEquals(bindings, compiler.compileOffline("bindings.yml", source, skills.keySet(), combos.keySet()));
        assertEquals(4, bindings.size());
        assertEquals("strike", bindings.get(new Input(RIGHT_CLICK, "STICK")).skill());
        assertEquals("spark", bindings.get(new Input(RIGHT_CLICK, "STICK", "mage")).skill());
        assertEquals(4, bindings.get(new Input(RIGHT_CLICK, "STICK", "guild:blade")).bufferTicks());
        assertEquals(Operation.RELEASE, bindings.get(new Input(RIGHT_CLICK, "STICK", "scout")).operation());
        var access = ClassAccess.link(skills, combos);
        access.validateBindings(bindings);
        access.validateBindings(compiler.compileOffline("bindings.yml",
                "- {trigger: swap_hand, material: stick, combo: pair}", skills.keySet(), combos.keySet()));
        var error = assertThrows(IllegalArgumentException.class, () -> compiler.compileOffline("bindings.yml",
                source + "- {trigger: right_click, material: stick, class: mage, action: interrupt}",
                skills.keySet(), combos.keySet()));
        assertTrue(error.getMessage().contains("$[4]: duplicate binding"), error.getMessage());
    }

    @Test void explicitClassRequiresADeclarationAndAccessToEveryStep() {
        var compiler = new BindingCompiler();
        var access = ClassAccess.link(skills, combos);
        String template = "- {trigger: swap_hand, material: stick, class: %s}";
        var fallback = new Input(RIGHT_CLICK, "STICK");
        assertThrows(IllegalArgumentException.class, () ->
                access.validateBindings(Map.of(fallback, new BindingCompiler.Binding("missing", false))));
        for (String fields : List.of("mage, combo: pair", "scout, skill: spark", "missing, action: release",
                "missing, action: interrupt", "missing, skill: open", "missing, combo: free")) {
            var inputs = compiler.compileOffline("bindings.yml", template.formatted(fields), skills.keySet(), combos.keySet());
            var error = assertThrows(IllegalArgumentException.class, () -> access.validateBindings(inputs), fields);
            assertTrue(error.getMessage().contains(fields.split(",")[0]), error.getMessage());
        }
        for (String id : List.of("null", "true", "[]", "Bad", "a:b:c", "mage, class: scout")) {
            var error = assertThrows(IllegalArgumentException.class, () -> compiler.compileOffline("bindings.yml",
                    template.formatted(id + ", skill: open"), skills.keySet(), combos.keySet()));
            assertTrue(error.getMessage().contains("$[0].class:"), error.getMessage());
        }
    }
}
