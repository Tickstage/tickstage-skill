package dev.tickstage.skill.compiler;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.Skill;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class EndZoneCompilerTest {
    private final SkillCompiler compiler = new SkillCompiler();
    private static final String ZONE = "radius: 3, interval: 2t, duration: 5s, onExpire: [{fx: blast}]";

    private Skill compile(String action) {
        return compiler.compile("ward.yml", "id: ward\nrelease: [{" + action + "}]");
    }

    private void rejects(String action, String path) {
        var error = assertThrows(IllegalArgumentException.class, () -> compile(action), action);
        assertTrue(error.getMessage().startsWith("ward.yml:2:"), error.getMessage());
        assertTrue(error.getMessage().contains("$.release[0]." + path + ":"), error.getMessage());
    }

    @Test void optionalKeyPreservesTheOriginalZoneHandlersAndValidation() {
        var unnamed = assertInstanceOf(Action.Zone.class, compile("zone: {" + ZONE + "}").release().getFirst());
        assertNull(unnamed.spec().key());
        var keyed = compile("zone: {key: storm:field, " + ZONE + "}");
        var spec = assertInstanceOf(Action.Zone.class, keyed.release().getFirst()).spec();
        assertEquals("storm:field", spec.key());
        assertEquals(List.of(new Action.Fx("blast")), spec.onExpire());
        assertThrows(IllegalArgumentException.class, () ->
                SkillValidation.effectsOnly(id -> false).check("ward.yml", keyed));
    }

    @Test void endZoneDoesNotRequireADeclarationInTheSameSkill() {
        var skill = compiler.compile("trigger.yml", """
                id: trigger
                target: self
                release:
                  - endZone: storm:field
                  - endZone: {key: other}
                  - endZone: {key: silent, expire: false}
                  - endZone: {key: detonate, expire: true}
                """);
        assertEquals(List.of(new Action.EndZone("storm:field", false), new Action.EndZone("other", false),
                new Action.EndZone("silent", false), new Action.EndZone("detonate", true)), skill.release());
        new SkillValidation(Map.of(), key -> false, type -> false, fx -> false).check("trigger.yml", skill);
    }

    @Test void rejectsMalformedKeysAndUnknownOrAmbiguousFieldsAtSource() {
        for (String key : List.of("''", "Upper", "1", "true", "null", "a:b:c", "a".repeat(97))) {
            rejects("zone: {key: " + key + ", " + ZONE + "}", "zone.key");
            rejects("endZone: " + key, "endZone");
            rejects("endZone: {key: " + key + "}", "endZone.key");
        }
        rejects("endZone: {expire: true}", "endZone.key");
        rejects("endZone: {key: fire, key: ice}", "endZone.key");
        rejects("endZone: {key: fire, actor: target}", "endZone.actor");
        rejects("zone: {key: fire, key: ice, " + ZONE + "}", "zone.key");
        for (String invalid : List.of("'true'", "yes", "1", "null", "[]"))
            rejects("endZone: {key: fire, expire: " + invalid + "}", "endZone.expire");
    }

    @Test void cannotEndZonesFromTimersBranchesOrPerTargetHandlers() {
        String nested = "[{endZone: {key: field, expire: true}}]";
        rejects("timeline: [{at: 0t, effects: " + nested + "}]", "timeline[0].effects[0].endZone");
        rejects("repeat: {count: 2, interval: 1t, effects: " + nested + "}", "repeat.effects[0].endZone");
        rejects("if: 'false', then: " + nested, "then[0].endZone");
        rejects("area: {radius: 2, effects: " + nested + "}", "area.effects[0].endZone");
        rejects("chain: {maxTargets: 1, radius: 2, interval: 1t, effects: " + nested + "}", "chain.effects[0].endZone");
        rejects("damage: {amount: 2, onDamage: " + nested + "}", "damage.onDamage[0].endZone");
        rejects("projectile: {speed: 3, range: 4, onHit: " + nested + "}", "projectile.onHit[0].endZone");
        for (String event : List.of("onEnter", "onPulse", "onExit", "onExpire"))
            rejects("zone: {key: field, radius: 2, duration: 5t, interval: 1t, " + event + ": " + nested + "}",
                    "zone." + event + "[0].endZone");
    }

    @Test void localAndTransitiveSharedCallsAreCheckedInTheirCallingScope(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("end.yml"), "id: finish\neffects: [{endZone: {key: field, expire: true}}]");
        Files.writeString(dir.resolve("wrap.yml"), "id: wrap\neffects: [{use: finish}]");
        var loaded = compiler.withLibrary(dir, SkillValidation.effectsOnly(id -> false));
        String base = "id: test\nfragments: {stop: [{endZone: field}]}\nrelease: [{call: stop}, {use: wrap}";
        assertEquals(List.of(new Action.EndZone("field", false), new Action.EndZone("field", true)),
                loaded.compile("test.yml", base + "]").release());
        var local = assertThrows(IllegalArgumentException.class, () -> loaded.compile("test.yml",
                base + ", {if: 'true', then: [{call: stop}]}]"));
        assertTrue(local.getMessage().contains("$.fragments.stop[0].endZone"), local.getMessage());
        for (String action : List.of("timeline: [{at: 0t, effects: [{use: wrap}]}]",
                "repeat: {count: 2, interval: 1t, effects: [{use: wrap}]}",
                "zone: {key: field, radius: 3, duration: 5s, interval: 2t, onExpire: [{use: wrap}]}")) {
            var shared = assertThrows(IllegalArgumentException.class, () ->
                    loaded.compile("test.yml", base + ", {" + action + "}]"));
            assertTrue(shared.getMessage().contains("$.release[2]."), shared.getMessage());
            assertTrue(shared.getMessage().contains("[0].use: shared fragment wrap cannot use endZone here"),
                    shared.getMessage());
        }
    }
}
