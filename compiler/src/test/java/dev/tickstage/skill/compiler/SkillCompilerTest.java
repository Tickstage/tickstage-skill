package dev.tickstage.skill.compiler;

import static org.junit.jupiter.api.Assertions.*;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.Skill;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class SkillCompilerTest {
    private final SkillCompiler compiler = new SkillCompiler();

    private Skill compile(String text) {
        return compiler.compile("雷击.yml", text);
    }

    private void rejects(String text, String path) {
        var error = assertThrows(IllegalArgumentException.class, () -> compile(text), text);
        assertTrue(error.getMessage().matches("(?s)雷击.yml:[1-9][0-9]*:[1-9][0-9]* .*"), error.getMessage());
        assertTrue(error.getMessage().contains(path), error.getMessage());
    }

    @Test
    void compilesStructuredActionsAndShorthandInOrder() {
        Skill skill = compile("""
                id: storm:arc
                name: 连锁闪电
                target: {range: 20.5}
                cast: {duration: 0.25s, interruptible: false}
                cooldown: 0.5m
                release:
                  - damage: {amount: caster.attack * 2 + target.health, type: magic}
                  - fx: arc
                  - delay: 5t
                  - repeat:
                      count: 3
                      interval: 0.05s
                      effects: [{damage: 10}]
                  - chain:
                      maxTargets: 4
                      radius: 5
                      interval: 1s
                      effects: [{fx: {id: storm:spark}}]
                """);
        assertEquals("storm:arc", skill.id());
        assertEquals("连锁闪电", skill.name());
        assertEquals(20.5, skill.range());
        assertFalse(skill.interruptible());
        assertEquals(5, skill.windupTicks());
        assertEquals(600, skill.cooldownTicks());
        assertEquals(5, skill.release().size());
        var damage = assertInstanceOf(Action.Damage.class, skill.release().get(0));
        assertEquals("magic", damage.type());
        assertEquals(Set.of("attack", "health"), damage.amount().attributes());
        assertEquals(new Action.Fx("arc"), skill.release().get(1));
        assertEquals(new Action.Delay(5), skill.release().get(2));
        var repeat = assertInstanceOf(Action.Repeat.class, skill.release().get(3));
        assertEquals(3, repeat.count());
        assertEquals(1, repeat.intervalTicks());
        assertEquals("physical", assertInstanceOf(Action.Damage.class, repeat.effects().getFirst()).type());
        assertEquals(new Action.Chain(4, 5, 20, List.of(new Action.Fx("storm:spark"))), skill.release().get(4));
    }

    @Test
    void appliesDefaultsAndAcceptsLimitValues() {
        var skill = compile("id: arc\nrelease: [{damage: caster.attack}]");
        assertEquals("arc", skill.name());
        assertEquals(16, skill.range());
        assertEquals(0, skill.windupTicks());
        assertEquals(0, skill.cooldownTicks());
        assertTrue(skill.interruptible());
        assertEquals(72000, compile("id: arc\ncooldown: 60m\ntarget: {range: 64}\nrelease: [{delay: 1t}]").cooldownTicks());
    }

    @Test
    void reportsFieldAndSourcePosition() {
        rejects("id: arc\nrelease: abc\0", "雷击.yml:2:13 $");
        rejects("id: arc\nid: bolt\nrelease: []", "雷击.yml:2:1 $.id");
        rejects("id: arc\nrelease:\n  - fx: {id: arc, typo: 1}", "雷击.yml:3:19 $.release[0].fx.typo");
        rejects("id: arc\nrelease: [{damage: {amount: '1 +'}}]", "$.release[0].damage.amount");
        rejects("id: arc\nrelease: [{repeat: {count: 1}}]", "$.release[0].repeat.interval");
        rejects("id: arc\nrelease: [{damage: {amount: 1, amount: 2}}]", "$.release[0].damage.amount");
    }

    @Test
    void rejectsInvalidFieldsAndTypes() {
        for (String field : List.of("name: 123", "name: null", "name: '  '", "name: " + "雷".repeat(129),
                "cast: {interruptible: 'true'}", "cast: {interruptible: yes}", "cast: {duration: -1t}",
                "target: {range: 64.00000000000000001}", "target: {range: 0}", "target: {range: '12'}", "target: {range: .nan}", "target: {range: 65}",
                "cooldown: 0.01s", "cooldown: 1.0t", "cooldown: 72001t", "cooldown: 10", "目标: 1")) {
            rejects("id: arc\n" + field + "\nrelease: [{fx: arc}]", "$." + field.split(":")[0]);
        }
        for (String id : List.of("中文", "a:b:c", "Foo", "a".repeat(97))) {
            rejects("id: " + id + "\nrelease: [{fx: arc}]", "$.id");
        }
    }

    @Test
    void rejectsMalformedAndNestedActions() {
        for (String action : List.of("damage: true", "damage: {amount: 1, type: Bad}", "fx: 1", "delay: 0s",
                "delay: 1t, fx: arc", "伤害: 10", "repeat: {count: 65, interval: 1t, effects: [{fx: arc}]}",
                "repeat: {count: 1.0, interval: 1t, effects: [{fx: arc}]}",
                "repeat: {count: 2, interval: 1t, effects: [{delay: 2t}]}",
                "chain: {maxTargets: 17, radius: 5, interval: 1t, effects: [{fx: arc}]}",
                "chain: {maxTargets: 1, radius: 5, interval: 0t, effects: [{fx: arc}]}")) {
            rejects("id: arc\nrelease: [{" + action + "}]", "$.release[0]");
        }
    }

    @Test
    void limitsSequencesAndExpandedActions() {
        rejects("id: arc\nrelease: []", "$.release");
        rejects("id: arc\nrelease:\n" + "  - fx: arc\n".repeat(65), "$.release");
        String repeat = "  - repeat:\n      count: 64\n      interval: 1t\n      effects:\n";
        String fx = "        - fx: arc\n";
        rejects("id: arc\nrelease:\n" + repeat + fx.repeat(17), "$.release[0].repeat.effects");
        String atLimit = "id: arc\nrelease:\n" + repeat + fx.repeat(16);
        assertEquals(1, compile(atLimit).release().size());
        rejects(atLimit + "  - fx: arc\n", "$.release");
    }

    @Test
    void rejectsUnsafeOrMalformedYaml() {
        for (String text : List.of("", "id: arc\nname: \"\\Uffffffff\"", "id: arc\nrelease: [", "id: arc\n---\nid: bolt",
                "id: !!java.lang.String arc\nrelease: [{fx: arc}]",
                "id: &a arc\nrelease: [{fx: *a}]", "id: arc\nrelease: &loop [*loop]",
                "id: arc\nrelease: [{fx: !custom arc}]", "<<: {id: arc}\nrelease: [{fx: arc}]",
                "[".repeat(100) + "]".repeat(100), "#" + "a".repeat(65536))) {
            rejects(text, "$");
        }
    }
}
