package dev.tickstage.skill.compiler;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.geometry.AreaTarget;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AreaTargetCompilerTest {
    private final SkillCompiler compiler = new SkillCompiler();

    private static SkillCompiler withStatus(String definition) {
        var status = new StatusCompiler().compile("ward.yml", "id: ward\nduration: 1s\n" + definition);
        return new SkillCompiler(Map.of("ward", status));
    }

    private static void rejects(SkillCompiler compiler, String source, String path) {
        var error = assertThrows(IllegalArgumentException.class, () -> compiler.compile("test.yml", source), source);
        assertTrue(error.getMessage().matches("test.yml:[1-9][0-9]*:[1-9][0-9]* .*"), error.getMessage());
        assertTrue(error.getMessage().contains(path + ":"), error.getMessage());
    }

    @Test void selectsRecipientsIndependentlyFromOriginAndPreservesZoneKey() {
        var release = compiler.compile("test.yml", """
                id: support
                release:
                  - area: {radius: 3, effects: [{damage: 1}]}
                  - area: {radius: 3, at: caster, target: allies, effects: [{heal: {amount: 3, target: target}}]}
                  - area: {radius: 2, at: target, target: party, effects: [{fx: flash}]}
                  - zone: {radius: 3, duration: 5t, interval: 1t, target: enemies, onPulse: [{damage: 2}]}
                  - zone: {key: aura, radius: 3, duration: 5t, interval: 1t, at: target, target: allies, onExit: [{fx: fade}]}
                  - zone: {radius: 2, duration: 5t, interval: 1t, target: party, onExpire: [{heal: 2}]}
                """).release();
        assertEquals(AreaTarget.ENEMIES, ((Action.Area) release.get(0)).target());
        var allies = ((Action.Area) release.get(1));
        assertTrue(allies.atCaster());
        assertEquals(AreaTarget.ALLIES, allies.target());
        assertFalse(((Action.Heal) allies.effects().getFirst()).self());
        var party = ((Action.Area) release.get(2));
        assertFalse(party.atCaster());
        assertEquals(AreaTarget.PARTY, party.target());
        assertEquals(AreaTarget.ENEMIES, ((Action.Zone) release.get(3)).spec().target());
        var aura = ((Action.Zone) release.get(4)).spec();
        assertFalse(aura.atCaster());
        assertEquals("aura", aura.key());
        assertEquals(AreaTarget.ALLIES, aura.target());
        var ward = ((Action.Zone) release.get(5)).spec();
        assertTrue(ward.atCaster());
        assertEquals(AreaTarget.PARTY, ward.target());
    }

    @Test void rejectsUnknownSelectorsAndMisplacedOriginFields() {
        for (String invalid : List.of("party", "allies", "enemies")) {
            rejects(compiler, "id: a\nrelease: [{area: {at: " + invalid + ", radius: 3, effects: [{heal: 2}]}}]",
                    "$.release[0].area.at");
        }
        for (String target : List.of("caster", "target", "ALLIES", "true", "null", "[party]")) {
            rejects(compiler, "id: a\nrelease: [{area: {radius: 3, target: " + target + ", effects: [{heal: 2}]}}]",
                    "$.release[0].area.target");
            rejects(compiler, "id: a\nrelease: [{zone: {radius: 3, target: " + target
                    + ", duration: 1s, interval: 1t, onPulse: [{heal: 2}]}}]", "$.release[0].zone.target");
        }
    }

    @Test void supportsBeneficialAndDefensiveStatusBranchesAndRemoval() {
        var skills = withStatus("""
                controls: [block_projectiles, reflect_projectiles]
                modifiers: [{attribute: attack, add: 2, multiplier: 1.1}]
                """);
        var skill = skills.compile("ward.yml", """
                id: support
                release:
                  - area:
                      radius: 4
                      target: party
                      effects:
                        - if: "true"
                          then: [{status: ward}, {heal: 3}, {fx: light}]
                          else: [{removeStatus: ward}, {resource: {id: mana, add: 1, target: target}}]
                """);
        assertInstanceOf(Action.Branch.class, ((Action.Area) skill.release().getFirst()).effects().getFirst());
    }

    @Test void rejectsHostileStatusDefinitionsEvenInUnreachableBranches() {
        for (var definition : List.of("controls: [root]", "controls: [stun]", "controls: [silence]",
                "controls: [block_projectiles, stun]", "pulse: {interval: 1t, damage: 1}", "onFull: {damage: 2}",
                "modifiers: [{attribute: attack, add: -1}]", "modifiers: [{attribute: attack, multiplier: 0.9}]")) {
            rejects(withStatus(definition), """
                    id: support
                    release:
                      - area:
                          radius: 4
                          target: allies
                          effects: [{if: 'true', then: [{heal: 3}], else: [{status: ward}]}]
                    """, "$.release[0].area.effects");
        }
    }

    @Test void checksEachZoneHandlerAfterExpansionAndReportsTheOffendingList() {
        for (var event : List.of("onEnter", "onPulse", "onExit", "onExpire")) {
            for (var effect : List.of("damage: 1", "knockback: 1", "pull: 1", "resource: {id: mana, consume: 2}")) {
                String source = """
                        id: ward
                        fragments:
                          hidden: [{if: 'false', then: [{%s}], else: [{fx: spark}]}]
                        release:
                          - zone:
                              key: aura
                              radius: 3
                              duration: 2s
                              interval: 5t
                              target: party
                              %s: [{call: hidden}]
                        """.formatted(effect, event);
                rejects(compiler, source, "$.release[0].zone." + event);
            }
        }
    }

    @Test void sharedFragmentsAreRecheckedAtFriendlyListsAndDuringLibraryLoading(@TempDir Path library) throws IOException {
        Files.writeString(library.resolve("hit.yml"), "id: hit\neffects: [{if: 'false', then: [{damage: 2}]}]");
        var linked = compiler.withLibrary(library, null);
        rejects(linked, """
                id: test
                release:
                  - area: {radius: 3, effects: [{use: hit}]}
                  - area: {radius: 4, target: party, effects: [{use: hit}]}
                """, "$.release[1].area.effects");
        Files.writeString(library.resolve("bad.yml"), """
                id: bad
                effects:
                  - zone: {target: allies, radius: 3, duration: 1s, interval: 1t, onPulse: [{use: hit}]}
                """);
        var error = assertThrows(IllegalArgumentException.class, () -> compiler.withLibrary(library, null));
        assertTrue(error.getMessage().contains("bad.yml:3:"), error.getMessage());
        assertTrue(error.getMessage().contains("$.effects[0].zone.onPulse:"), error.getMessage());
    }
}
