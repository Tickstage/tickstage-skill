package dev.tickstage.skill.compiler;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.resource.ResourceDefinition;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ResourceCompilerTest {
    private final ResourceCompiler definitions = new ResourceCompiler();
    private final SkillCompiler skills = new SkillCompiler();

    @Test void loadsDefinitionsWithDefaultsAndNamespacedKeys() {
        var resources = definitions.compile("resources.yml", """
                mana: {max: 100}
                hero:energy: {max: 50.5, initial: 0, regenPerSecond: 2.5}
                """);
        assertEquals(Map.of("mana", new ResourceDefinition(100, 100, 0),
                "hero:energy", new ResourceDefinition(50.5, 0, 2.5)), resources);
        assertThrows(UnsupportedOperationException.class, resources::clear);
        assertTrue(definitions.compile("resources.yml", "{}").isEmpty());
    }

    @Test void resourceNamesAreOptionalAndKeepTheResourceId() {
        var label = "🔥".repeat(16);
        var resources = definitions.compile("resources.yml", """
                mana: {max: 100}
                emberblade:heat: {max: 100, name: 热量, initial: 20}
                rage: {name: '%s', max: 20}
                """.formatted(label));
        assertNull(new ResourceDefinition(100, 100, 0).name());
        assertNull(resources.get("mana").name());
        assertEquals(new ResourceDefinition(100, 20, 0, "热量"), resources.get("emberblade:heat"));
        assertEquals(label, resources.get("rage").name());
    }

    @Test void invalidDisplayNamesFailAtTheirSourceAndInDirectConstruction() {
        for (var label : List.of("", "  ", "\u3000", "\u00a0", "a\nb", "a\u0080b", "a".repeat(33), "🔥".repeat(16) + "a"))
            assertThrows(IllegalArgumentException.class, () -> new ResourceDefinition(10, 10, 0, label));
        for (var name : List.of("''", "'  '", "'\u00a0'", "\"a\\nb\"", "\"a\\u007fb\"", "\"a\\u0080b\"",
                "'" + "🔥".repeat(16) + "a'", "null", "true", "42", "{}", "[]", "Heat, name: Flame")) {
            var error = assertThrows(IllegalArgumentException.class,
                    () -> definitions.compile("r.yml", "sword:rage: {max: 20, name: " + name + "}"), name);
            assertTrue(error.getMessage().contains("$.sword:rage.name:"), error.getMessage());
        }
    }

    @Test void bindsCostAndResourceActionsAcrossScopes() {
        var skill = skills.compile("heal.yml", """
                id: heal
                cost: {mana: 20, energy: 2.5, free: 0}
                release:
                  - resource: {id: mana, add: 10}
                  - repeat: {count: 2, interval: 1s, effects: [{resource: {id: energy, consume: 1.5, target: target}}]}
                  - chain: {maxTargets: 2, radius: 4, interval: 1t, effects: [{resource: {id: energy, add: 2, target: caster}}]}
                  - projectile: {speed: 25, range: 8, onHit: [{resource: {id: mana, consume: 4}}]}
                """);
        assertEquals(Map.of("mana", 20.0, "energy", 2.5, "free", 0.0), skill.cost());
        assertEquals(new Action.Resource("mana", 10, true), skill.release().getFirst());
        var repeat = assertInstanceOf(Action.Repeat.class, skill.release().get(1));
        assertEquals(new Action.Resource("energy", -1.5, false), repeat.effects().getFirst());
        var chain = assertInstanceOf(Action.Chain.class, skill.release().get(2));
        assertEquals(new Action.Resource("energy", 2, true), chain.effects().getFirst());
        var projectile = assertInstanceOf(Action.Projectile.class, skill.release().get(3));
        assertEquals(new Action.Resource("mana", -4, true), projectile.onHit().getFirst());
        assertTrue(skills.compile("free.yml", "id: free\nrelease: [{fx: glow}]").cost().isEmpty());
    }

    @Test void rejectsInvalidResourceFieldsAtSource() {
        for (String field : List.of("max: 0", "max: -1", "max: '1'", "max: .inf",
                "initial: -1", "initial: 100.00000000000000001", "regenPerSecond: -1", "regen: 5",
                "initial: 1, initial: 2", "initial: " + "9".repeat(310), "initial: 0." + "0".repeat(330) + "1")) {
            String body = "mana: {" + (field.startsWith("max:") ? "" : "max: 100, ") + field + "}";
            var error = assertThrows(IllegalArgumentException.class, () -> definitions.compile("r.yml", body), body);
            assertTrue(error.getMessage().contains("$.mana." + field.split(":")[0] + ":"), error.getMessage());
        }
        for (String text : List.of("mana: {}", "mana: 42", "Mana: {max: 10}", "[]", "true: {max: 1}"))
            assertThrows(IllegalArgumentException.class, () -> definitions.compile("r.yml", text));
    }

    @Test void duplicateDynamicKeysReportSecondOccurrence() {
        var duplicate = assertThrows(IllegalArgumentException.class,
                () -> definitions.compile("r.yml", "mana: {max: 10}\nmana: {max: 20}"));
        assertEquals("r.yml:2:1 $.mana: duplicate field", duplicate.getMessage());
        var cost = assertThrows(IllegalArgumentException.class, () ->
                skills.compile("s.yml", "id: heal\ncost:\n  mana: 2\n  mana: 3\nrelease: [{fx: hit}]"));
        assertEquals("s.yml:4:3 $.cost.mana: duplicate field", cost.getMessage());
    }

    @Test void enforcesCostLimitAtCostPath() {
        StringBuilder yaml = new StringBuilder("id: heal\nrelease: [{fx: hit}]\ncost:\n");
        for (int i = 0; i < 16; i++) yaml.append("  mana").append(i).append(": 1\n");
        assertEquals(16, skills.compile("s.yml", yaml.toString()).cost().size());
        yaml.append("  energy: 1\n");
        var error = assertThrows(IllegalArgumentException.class, () -> skills.compile("s.yml", yaml.toString()));
        assertTrue(error.getMessage().contains("$.cost:"), error.getMessage());
    }

    @Test void rejectsInvalidCostsAndAmbiguousActions() {
        for (String cost : List.of("{mana: -1}", "{mana: '5'}", "{Mana: 5}", "1", "[]", "{mana: .nan}")) {
            var error = assertThrows(IllegalArgumentException.class,
                    () -> skills.compile("s.yml", "id: heal\ncost: " + cost + "\nrelease: [{fx: hit}]"));
            assertTrue(error.getMessage().contains("$.cost"), error.getMessage());
        }
        for (String body : List.of("id: mana", "id: mana, add: 1, consume: 1", "id: mana, add: 0",
                "id: mana, consume: -1", "id: mana, consume: 0", "id: mana, add: 1, target: self",
                "id: Mana, add: 1", "id: mana, add: '1'", "add: 1", "id: mana, add: 1, extra: 2")) {
            var error = assertThrows(IllegalArgumentException.class, () ->
                    skills.compile("s.yml", "id: heal\nrelease: [{resource: {" + body + "}}]"));
            assertTrue(error.getMessage().contains("$.release[0].resource"), error.getMessage());
        }
    }
}
