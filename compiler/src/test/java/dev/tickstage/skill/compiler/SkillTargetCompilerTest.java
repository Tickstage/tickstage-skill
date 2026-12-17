package dev.tickstage.skill.compiler;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.geometry.AreaTarget;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SkillTargetCompilerTest {
    private final SkillCompiler compiler = new SkillCompiler();

    private static Skill compile(SkillCompiler compiler, String body) {
        return compiler.compile("aid.yml", "id: aid\n" + body);
    }

    private static void rejects(SkillCompiler compiler, String body, String path) {
        var error = assertThrows(IllegalArgumentException.class, () -> compile(compiler, body), body);
        assertTrue(error.getMessage().matches("aid.yml:[1-9][0-9]*:[1-9][0-9]* .*"), error.getMessage());
        assertTrue(error.getMessage().contains(path + ":"), error.getMessage());
    }

    @Test void defaultsAndLegacyTargetsRemainCompatible() {
        for (String target : List.of("", "target: {}\n", "target: {type: enemy}\n", "target: {range: 16}\n")) {
            var skill = compile(compiler, target + "release: [{damage: 1}]");
            assertEquals(Skill.Target.ENEMY, skill.target());
            assertFalse(skill.selfTarget());
            assertFalse(skill.allyTarget());
            assertEquals(16, skill.range());
        }
        var enemy = compile(compiler, "target: {type: enemy, range: 64}\nrelease: [{damage: 2}]");
        assertEquals(64, enemy.range());
        var self = compile(compiler, "target: self\nrelease: [{heal: 1}]");
        assertEquals(Skill.Target.SELF, self.target());
        assertTrue(self.selfTarget());
        assertFalse(self.allyTarget());
        rejects(compiler, "target: self\nrelease: [{damage: 1}]", "$.release");
    }

    @Test void allySupportsSafeActionsRepeatsAndFriendlyAreas() {
        var ward = new StatusCompiler().compile("ward.yml", "id: ward\nduration: 2s\ncontrols: [block_projectiles]");
        var skill = compile(new SkillCompiler(Map.of("ward", ward)), """
                target: {type: ally, range: 12.5}
                release:
                  - heal: {amount: 5, target: target}
                  - delay: 1t
                  - repeat:
                      count: 2
                      interval: 3t
                      effects: [{status: ward}, {resource: {id: mana, target: target, add: 2}}]
                  - if: "target.health < 4"
                    then: [{fx: light}]
                    else: [{removeStatus: ward}]
                  - area: {radius: 2, target: allies, effects: [{fx: spark}]}
                  - area: {radius: 4, target: party, at: caster, effects: [{heal: 2}]}
                """);
        assertTrue(skill.allyTarget());
        assertFalse(skill.selfTarget());
        assertEquals(Skill.Target.ALLY, skill.target());
        assertEquals(12.5, skill.range());
        assertFalse(((Action.Heal) skill.release().getFirst()).self());
        assertEquals(AreaTarget.ALLIES, ((Action.Area) skill.release().get(4)).target());
        assertEquals(AreaTarget.PARTY, ((Action.Area) skill.release().get(5)).target());
        assertEquals(16, compile(compiler, "target: {type: ally}\nrelease: [{fx: spark}]").range());
    }

    @Test void rejectsAmbiguousAndMalformedTargetsAtTheField() {
        for (var type : List.of("self", "allies", "enemies", "party", "ALLY", "null", "true", "4", "[]")) {
            rejects(compiler, "target: {type: " + type + "}\nrelease: [{fx: hit}]", "$.target.type");
        }
        for (var type : List.of("ally", "enemy", "allies"))
            rejects(compiler, "target: " + type + "\nrelease: [{fx: hit}]", "$.target");
        for (var range : List.of("0", "64.1", "'1'"))
            rejects(compiler, "target: {type: ally, range: " + range + "}\nrelease: [{heal: 1}]", "$.target.range");
        rejects(compiler, "target: {type: enemy, type: ally}\nrelease: [{fx: hit}]", "$.target.type");
        rejects(compiler, "target: {type: ally, at: target}\nrelease: [{fx: hit}]", "$.target.at");
    }

    @Test void allyRestrictionsApplyAfterActionCompilation() {
        var root = new StatusCompiler().compile("root.yml", "id: root\nduration: 1s\ncontrols: [root]");
        var skills = new SkillCompiler(Map.of("root", root));
        for (String action : List.of("damage: 1", "pull: 1", "dash: 1", "knockback: 1", "status: root",
                "resource: {id: mana, consume: 1}", "endZone: trap",
                "zone: {target: party, radius: 4, duration: 1s, interval: 1t, onPulse: [{heal: 1}]}",
                "area: {radius: 4, effects: [{fx: arc}]}",
                "area: {target: enemies, radius: 2, effects: [{heal: 2}]}",
                "chain: {radius: 2, maxTargets: 2, interval: 1t, effects: [{heal: 1}]}",
                "projectile: {speed: 20, range: 8, onHit: [{fx: spark}]}",
                "repeat: {count: 2, interval: 1t, effects: [{damage: 3}]}",
                "if: 'false', then: [{damage: 1}]",
                "timeline: [{at: 0t, effects: [{dash: 2}]}]")) {
            var release = "release: [{" + action + "}]";
            assertDoesNotThrow(() -> compile(skills, release), action);
            rejects(skills, "target: {type: ally}\n" + release, "$.release");
        }
    }

    @Test void validatesSharedAndLocalFragmentsAgainstTheReceivingSkill(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("support.yml"), "id: support\neffects: [{heal: {amount: 2, target: target}}]");
        Files.writeString(dir.resolve("unsafe.yml"), "id: unsafe\neffects: [{if: 'false', then: [{damage: 1}]}]");
        Files.writeString(dir.resolve("wrapper.yml"), "id: wrapper\neffects: [{use: unsafe}]");
        var linked = compiler.withLibrary(dir, null);
        assertFalse(compile(linked, "target: {type: enemy}\nrelease: [{use: wrapper}]").allyTarget());
        String ally = "target: {type: ally}\nfragments: {local: [{use: wrapper}]}\n";
        rejects(linked, ally + "release: [{call: local}]", "$.release");
        rejects(linked, ally + "release: [{repeat: {count: 1, interval: 1t, effects: [{use: unsafe}]}}]", "$.release");
        assertTrue(compile(linked, "target: {type: ally}\nrelease: [{use: support}]").allyTarget());
    }
}
