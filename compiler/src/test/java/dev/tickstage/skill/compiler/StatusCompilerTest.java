package dev.tickstage.skill.compiler;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.combat.Modifier;
import dev.tickstage.skill.core.status.StatusDefinition;
import dev.tickstage.skill.core.status.StatusDefinition.Refresh;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class StatusCompilerTest {
    private final StatusCompiler compiler = new StatusCompiler();
    private final StatusDefinition fire = compiler.compile("fire.yml", "id: fire\nduration: 3s");

    @Test void defaultsAndOptionalEffects() {
        assertEquals(new StatusDefinition("fire", 60, 1, Refresh.RESET, List.of(), 0, null, null), fire);
        var status = compiler.compile("fire.yml", """
                id: spell:fire
                duration: 0.5m
                maxStacks: 1024
                refresh: extend
                modifiers:
                  - {attribute: attack, add: -1, multiplier: 1.2}
                  - {attribute: speed, multiplier: 0}
                  - {attribute: armor, add: 4}
                pulse: {interval: 0.25s, damage: {amount: caster.attack + target.health, type: fire}}
                onFull: {damage: 10}
                """);
        assertEquals("spell:fire", status.id());
        assertEquals(600, status.durationTicks());
        assertEquals(1024, status.maxStacks());
        assertEquals(Refresh.EXTEND, status.refresh());
        assertEquals(List.of(new Modifier("attack", -1, 1.2), new Modifier("speed", 0, 0),
                new Modifier("armor", 4, 1)), status.modifiers());
        assertEquals(5, status.intervalTicks());
        assertEquals("fire", status.periodic().type());
        assertEquals(Set.of("attack", "health"), status.periodic().amount().attributes());
        assertEquals("physical", status.onFull().type());
        assertEquals(10, status.onFull().amount().evaluate(null, null, null));
        assertEquals(Refresh.KEEP, compiler.compile("ice.yml", "id: ice\nduration: 1t\nrefresh: keep").refresh());
    }

    @Test void invalidStatusReportsPathAndPosition() {
        for (var invalid : List.of("duration: 0t", "duration: 0.01s", "duration: 61m", "duration: 1",
                "maxStacks: 0", "maxStacks: 1025", "maxStacks: 1.0", "refresh: KEEP", "typo: 1",
                "modifiers: []", "modifiers: [{attribute: attack}]", "modifiers: [{add: 4}]",
                "modifiers: [{attribute: attack, multiplier: -0.1}]", "modifiers: [{attribute: x, add: '5'}]",
                "modifiers: [{attribute: x, add: " + "9".repeat(310) + "}]",
                "modifiers: [{attribute: x, multiplier: -0." + "0".repeat(330) + "1}]",
                "modifiers: [{attribute: x, add: 1, typo: 1}]", "pulse: {interval: 1t}",
                "pulse: {interval: 0t, damage: 2}", "pulse: {damage: 1}",
                "onFull: {damage: {amount: '1 +'}}", "onFull: {fx: fire}")) {
            String duration = invalid.startsWith("duration:") ? "" : "duration: 1s\n";
            var error = assertThrows(IllegalArgumentException.class,
                    () -> compiler.compile("fire.yml", "id: fire\n" + duration + invalid), invalid);
            assertTrue(error.getMessage().matches("fire.yml:[1-9][0-9]*:[1-9][0-9]* .*"), error.getMessage());
            assertTrue(error.getMessage().contains("$." + invalid.split(":")[0]), error.getMessage());
        }
    }

    @Test void bindsSharedDefinitionsInNestedEffectsAndCopiesRegistry() {
        var registry = new HashMap<>(Map.of("fire", fire));
        var skills = new SkillCompiler(registry);
        registry.clear();
        var actions = skills.compile("spark.yml", """
                id: spark
                release:
                  - status: fire
                  - removeStatus: fire
                  - repeat:
                      count: 2
                      interval: 1s
                      effects: [{status: {id: fire, stacks: 1024, target: caster}}]
                  - chain:
                      maxTargets: 2
                      radius: 4
                      interval: 1t
                      effects: [{removeStatus: {id: fire, target: caster}}, {status: {id: fire, target: target}}]
                """).release();
        assertEquals(new Action.Status(fire, 1, false), actions.getFirst());
        assertEquals(new Action.RemoveStatus("fire", false), actions.get(1));
        var repeat = assertInstanceOf(Action.Repeat.class, actions.get(2));
        assertEquals(new Action.Status(fire, 1024, true), repeat.effects().getFirst());
        var chain = assertInstanceOf(Action.Chain.class, actions.get(3));
        assertEquals(new Action.RemoveStatus("fire", true), chain.effects().getFirst());
        assertSame(fire, assertInstanceOf(Action.Status.class, chain.effects().getLast()).definition());
    }

    @Test void rejectsUnknownReferencesAndInvalidArguments() {
        assertThrows(IllegalArgumentException.class, () -> new SkillCompiler(Map.of("ice", fire)));
        var skills = new SkillCompiler(Map.of("fire", fire));
        for (String action : List.of("status: missing", "removeStatus: missing", "status: {id: missing}",
                "status: {stacks: 1}", "status: {id: fire, stacks: 0}", "status: {id: fire, stacks: 1025}",
                "status: {id: fire, target: self}", "removeStatus: {id: fire, stacks: 1}",
                "removeStatus: {id: fire, target: false}", "status: {id: fire, typo: 2}")) {
            var error = assertThrows(IllegalArgumentException.class,
                    () -> skills.compile("spark.yml", "id: spark\nrelease: [{" + action + "}]"), action);
            assertTrue(error.getMessage().contains("$.release[0]." + action.split(":")[0]), error.getMessage());
        }
    }
}
