package dev.tickstage.skill.compiler;

import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.passive.Passive;
import dev.tickstage.skill.core.passive.PassiveTrigger;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class PassiveCompilerTest {
    private static final SkillCompiler COMPILER = new SkillCompiler();
    private static final Map<String, Skill> SKILLS = Map.of(
            "arc", COMPILER.compile("arc.yml", "id: arc\nrelease: [{damage: 1}]"),
            "spell:shield", COMPILER.compile("shield.yml", "id: spell:shield\ntarget: self\nrelease: [{heal: 1}]"),
            "aid", COMPILER.compile("aid.yml", "id: aid\ntarget: {type: ally}\nrelease: [{heal: 1}]"),
            "charge", COMPILER.compile("charge.yml", "id: charge\ncharge: {max: 1s}\nrelease: [{damage: 1}]"));

    private List<Passive> compile(String yaml) {
        return new PassiveCompiler().compile("passives.yml", yaml, SKILLS);
    }

    private void rejects(String yaml, String detail) {
        var error = assertThrows(IllegalArgumentException.class, () -> compile(yaml));
        assertTrue(error.getMessage().startsWith("passives.yml:"), error.getMessage());
        assertTrue(error.getMessage().contains(detail), error.getMessage());
    }

    @Test void acceptsEmptyAndPreservesDeclarationOrderIncludingRepeatedTriggers() {
        assertEquals(List.of(), compile("[]"));
        var passives = compile("""
                - {id: ward, trigger: damaged, skill: spell:shield}
                - {id: sword:arc, trigger: melee_hit, skill: arc}
                - {id: thorns, trigger: damaged, skill: arc}
                """);
        assertEquals(List.of(
                new Passive("ward", PassiveTrigger.DAMAGED, "spell:shield"),
                new Passive("sword:arc", PassiveTrigger.MELEE_HIT, "arc"),
                new Passive("thorns", PassiveTrigger.DAMAGED, "arc")), passives);
        assertThrows(UnsupportedOperationException.class, passives::clear);
    }

    @Test void duplicateIdIsReportedAtTheSecondDeclarationEvenForAnotherTrigger() {
        rejects("""
                - {id: ward, trigger: damaged, skill: spell:shield}
                - {id: ward, trigger: melee_hit, skill: arc}
                """, "passives.yml:2:8 $[1].id: duplicate passive id: ward");
    }

    @Test void rejectsInvalidTriggersReferencesAndFieldsAtSource() {
        String start = "- {id: spark, trigger: damaged, skill: ";
        rejects(start + "missing}", "$[0].skill: unknown skill: missing");
        rejects(start + "charge}", "$[0].skill: passive cannot trigger a charged skill");
        rejects(start + "false}", "$[0].skill: expected string");
        rejects(start + "arc, chance: 1}", "$[0].chance: unknown field");
        rejects(start + "arc, skill: arc}", "$[0].skill: duplicate field");
        rejects("- {id: spark, trigger: damaged}", "$[0].skill: missing field");
        rejects("- {id: spark, trigger: hit, skill: arc}", "$[0].trigger: expected melee_hit or damaged");
        rejects("- {id: Bad, trigger: damaged, skill: arc}", "$[0].id: invalid identifier");
    }

    @Test void enemyEventsCannotTriggerDirectAllySkills() {
        for (var trigger : List.of("melee_hit", "damaged")) {
            rejects("- {id: helper, trigger: " + trigger + ", skill: aid}",
                    "$[0].skill: passive cannot trigger an ally skill: aid");
        }
    }

    @Test void validatesSequenceTagAndSize() {
        rejects("{}", "$: expected non-empty sequence");
        rejects("!!set []", "$: expected non-empty sequence");
        rejects("&unsafe []", "$: anchors and aliases are disabled");
        var full = IntStream.range(0, 64)
                .mapToObj(i -> "- {id: hit" + i + ", trigger: melee_hit, skill: arc}")
                .collect(Collectors.joining("\n"));
        assertEquals(64, compile(full).size());
        rejects(full + "\n- {id: another, trigger: melee_hit, skill: arc}", "$: expected at most 64 passives");
    }
}
