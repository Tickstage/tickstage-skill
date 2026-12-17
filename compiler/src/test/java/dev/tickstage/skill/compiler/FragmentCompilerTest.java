package dev.tickstage.skill.compiler;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.Skill;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class FragmentCompilerTest {
    private final SkillCompiler compiler = new SkillCompiler();

    private Skill compile(String body) {
        return compiler.compile("local.yml", "id: spark\n" + body);
    }

    private void rejects(String body, String expected) {
        var error = assertThrows(IllegalArgumentException.class, () -> compile(body));
        assertTrue(error.getMessage().startsWith("local.yml:"), error.getMessage());
        assertTrue(error.getMessage().contains(expected), error.getMessage());
    }

    @Test void inlinesForwardReferencesInOrderAndPreservesSkillMetadata() {
        var skill = compile("""
                cooldown: 5s
                cost: {mana: 4}
                marks: {hit: 3t}
                fragments:
                  main: [{timeline: [{at: hit, effects: [{call: burst}]}]}]
                  burst: [{call: flash}, {damage: 5}]
                  flash: [{fx: lightning_arc}]
                release: [{call: main}, {call: flash}]
                """);
        assertEquals(100, skill.cooldownTicks());
        assertEquals(4.0, skill.cost().get("mana"));
        assertEquals(4, skill.release().size());
        assertEquals(new Action.Delay(3), skill.release().getFirst());
        assertEquals(new Action.Fx("lightning_arc"), skill.release().get(1));
        assertInstanceOf(Action.Damage.class, skill.release().get(2));
        assertEquals(skill.release().get(1), skill.release().getLast());
    }

    @Test void bindsArgumentsInCallerScopeAndRestoresShadowedNames() {
        var skill = compile("""
                fragments:
                  outer:
                    params: {power: required}
                    effects:
                      - call: {id: inner, args: {power: 'param.power * 2'}}
                      - heal: param.power
                  inner:
                    params: {power: required, extra: 1}
                    effects:
                      - damage: 'param.power + caster.attack + param.extra'
                      - extension: {id: demo:mark, args: {amount: '-param.power'}, options: {label: param.power}}
                release:
                  - call: {id: outer, args: {power: 'caster.attack + skill.level'}}
                  - call: {id: outer, args: {power: 5}}
                """);
        var actor = java.util.UUID.randomUUID();
        int[] reads = {0};
        var hit = assertInstanceOf(Action.Damage.class, skill.release().getFirst());
        assertEquals(17, hit.amount().number((a, k) -> { reads[0]++; return 4; }, actor, actor, 2));
        assertEquals(1, reads[0]);
        var extension = assertInstanceOf(Action.Extension.class, skill.release().get(1));
        assertEquals(-12, extension.args().get("amount").number((a, k) -> 4, actor, actor, 2));
        assertEquals("param.power", extension.options().get("label"));
        assertEquals(6, ((Action.Heal) skill.release().get(2)).amount().number((a, k) -> 4, actor, actor, 2));
        assertEquals(5, ((Action.Heal) skill.release().getLast()).amount().number((a, k) -> 4, actor, actor, 2));
    }

    @Test void checksUnusedTemplatesAndArgumentsAtTheirSource() {
        String prefix = "fragments: {hit: {params: {n: required}, effects: [{damage: param.n}]}}\nrelease: ";
        rejects(prefix + "[{call: hit}]", "missing required argument n");
        rejects(prefix + "[{call: {id: hit, args: {other: 1}}}]", "unknown argument other");
        rejects(prefix + "[{call: {id: hit, args: {n: param.n}}}]", "Unknown parameter param.n");
        rejects(prefix + "[{call: {id: hit, args: {}}}]", "1..16");
        rejects(prefix.replace("param.n", "param.m") + "[{damage: 1}]", "Unknown parameter param.m");
        rejects(prefix.replace("required", "param.n") + "[{damage: 1}]", "Unknown parameter param.n");
        rejects(prefix.replace("n: required", "Bad: 1") + "[{damage: 1}]", "expected parameter name");
        rejects(prefix + "[{call: {id: hit, args: {n: 1}}}, {damage: param.n}]", "Unknown parameter param.n");
    }

    @Test void expandsInsideAllEffectLists() {
        var skill = compile("""
                fragments:
                  hit: [{fx: hit}]
                  shot: [{projectile: {speed: 8, range: 5, onHit: [{call: hit}]}}]
                  splash: [{area: {radius: 2, effects: [{call: hit}]}}]
                release:
                  - repeat: {count: 2, interval: 1t, effects: [{call: shot}]}
                  - timeline: [{at: 0t, effects: [{call: splash}]}]
                  - chain: {maxTargets: 2, radius: 4, interval: 1t, effects: [{call: hit}]}
                  - if: "true"
                    then: [{call: hit}]
                    else: [{call: hit}]
                  - damage: {amount: 1, onDamage: [{call: hit}]}
                  - zone: {radius: 2, interval: 1t, duration: 5t, onPulse: [{call: hit}]}
                """);
        var release = skill.release();
        var hit = List.of(new Action.Fx("hit"));
        var repeat = assertInstanceOf(Action.Repeat.class, release.getFirst());
        assertEquals(hit, assertInstanceOf(Action.Projectile.class, repeat.effects().getFirst()).onHit());
        assertEquals(hit, assertInstanceOf(Action.Area.class, release.get(1)).effects());
        assertEquals(hit, assertInstanceOf(Action.Chain.class, release.get(2)).effects());
        var branch = assertInstanceOf(Action.Branch.class, release.get(3));
        assertEquals(hit, branch.thenActions());
        assertEquals(hit, branch.elseActions());
        assertEquals(hit, assertInstanceOf(Action.Damage.class, release.get(4)).onDamage());
        assertEquals(hit, assertInstanceOf(Action.Zone.class, release.get(5)).spec().onPulse());
    }

    @Test void checksEveryCallersScopeAfterSuccessInWiderScope() {
        for (String action : List.of("timeline: [{at: 0t, effects: [{call: outer}]}]",
                "repeat: {count: 2, interval: 1t, effects: [{call: outer}]}",
                "if: 'true', then: [{call: outer}]")) {
            rejects("fragments: {outer: [{call: inner}], inner: [{delay: 1t}]}\nrelease: [{call: outer}, {"
                    + action + "}]", "$.fragments.inner[0].delay: unknown field");
        }
    }

    @Test void validatesUnusedDefinitionsDuplicatesAndReferencesAtSource() {
        rejects("release: [{call: absent}]", "$.release[0].call: unknown fragment");
        rejects("release: [{call: {id: hit}}]", "$.release[0].call");
        rejects("release: [{call: a, fx: b}]", "$.release[0]: expected exactly one action");
        String unused = "release: [{fx: hit}]\nfragments:\n";
        rejects(unused + "  a: [{fx: hit}]\n  a: [{fx: again}]", "5:3 $.fragments.a: duplicate field");
        rejects(unused + "  Bad: [{fx: hit}]", "$.fragments.Bad: invalid identifier");
        rejects(unused + "  a: []", "$.fragments.a: expected non-empty sequence");
        rejects(unused + "  a: [{call: absent}]", "$.fragments.a[0].call: unknown fragment");
        rejects(unused + "  a: [{call: a}]", "fragment cycle: a -> a");
        rejects(unused + "  a: [{if: 'false', then: [{call: b}]}]\n  b: [{call: a}]",
                "$.fragments.b[0].call: fragment cycle: a -> b -> a");
    }

    @Test void checksUnusedDefinitionsWithoutAttachingTheirDependenciesOrImposingTheSkillTarget() {
        String yaml = """
                id: ward
                target: self
                fragments:
                  spare:
                    - damage: caster.spell_power
                    - extension: {id: 'demo:mark', args: {power: caster.spell_power}}
                release: [{heal: caster.health}]
                """;
        var checks = new SkillValidation(Map.of(), Set.of("health", "spell_power")::contains,
                "physical"::equals, id -> false);
        var skill = compiler.compile("ward.yml", yaml, checks);
        assertEquals(1, skill.release().size());
        assertEquals(Set.of("health"), skill.requiredAttributes(true));
        assertTrue(skill.extensions().isEmpty());
        var called = yaml.replace("heal: caster.health", "call: spare");
        var error = assertThrows(IllegalArgumentException.class, () -> compiler.compile("ward.yml", called, checks));
        assertTrue(error.getMessage().contains("$.release: Self cast cannot damage itself"), error.getMessage());
    }

    @Test void checksIsolatedWorkLimitsAndNestedDefinitionsEvenWithoutAnExternalCatalog() {
        String overloaded = "{repeat: {count: 64, interval: 1t, effects: ["
                + "{damage: 1}, ".repeat(15) + "{damage: 1}]}}";
        rejects("fragments: {heavy: [" + overloaded + ", {damage: 1}]}\nrelease: [{damage: 1}]",
                "$.fragments.heavy: Expanded action count exceeds 1024");
        String nested = """
                id: ward
                fragments:
                  outer: [{call: inner}]
                  inner: [{if: 'false', then: [{fx: missing}]}]
                release: [{heal: 1}]
                """;
        var error = assertThrows(IllegalArgumentException.class,
                () -> compiler.compile("ward.yml", nested, SkillValidation.effectsOnly(id -> false)));
        assertTrue(error.getMessage().contains("ward.yml:4:10 $.fragments.inner:"), error.getMessage());
        assertDoesNotThrow(() -> compiler.compile("ward.yml", nested));
    }

    @Test void enforcesCallDepthAndCapsExpandedBranchTrees() {
        var linear = new StringBuilder("release: [{call: f0}]\nfragments:\n");
        var tree = new StringBuilder(linear);
        for (int i = 0; i < 15; i++) {
            String next = "[{call: f" + (i + 1) + "}]";
            linear.append("  f").append(i).append(": ").append(next).append("\n");
            tree.append("  f").append(i).append(": [{if: 'true', then: ").append(next)
                    .append(", else: ").append(next).append("}]\n");
        }
        assertEquals(List.of(new Action.Fx("ok")), compile(linear + "  f15: [{fx: ok}]").release());
        rejects(linear + "  f15: [{call: f16}]\n  f16: [{fx: ok}]", "fragment call depth exceeds 16");
        rejects(tree + "  f15: [{fx: ok}]", "fragment expansion exceeds 1024 actions");
    }

    @Test void limitsIndividualListsAfterInliningAndPreservesRuntimeBudget() {
        String eight = "fragments: {a: [" + "{fx: hit}, ".repeat(7) + "{fx: hit}]}\n";
        rejects(eight + "release: [" + "{call: a}, ".repeat(8) + "{call: a}]", "expanded sequence exceeds 64");
        rejects(eight + "release: [{if: 'true', then: [{call: a}, {call: a}, {fx: extra}]}]", "expanded sequence exceeds 16");
        rejects(eight + "release: [{repeat: {count: 64, interval: 1t, effects: [{call: a}, {call: a}]}}, {fx: extra}]",
                "Expanded action count exceeds 1024");
    }

    @Test void bindingsAreIsolatedAcrossCompilationsOnTheSameCompiler() {
        IntStream.range(0, 50).parallel().forEach(i -> {
            String fx = "hit" + i;
            var skill = compile("fragments: {burst: [{fx: " + fx + "}]}\nrelease: [{call: burst}]");
            assertEquals(List.of(new Action.Fx(fx)), skill.release());
        });
        rejects("release: [{call: burst}]", "unknown fragment: burst");
    }
}
