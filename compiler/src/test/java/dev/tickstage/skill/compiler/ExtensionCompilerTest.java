package dev.tickstage.skill.compiler;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.resource.ResourceDefinition;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class ExtensionCompilerTest {
    private final SkillCompiler compiler = new SkillCompiler();

    private Skill compile(String body) {
        return compiler.compile("mark.yml", "id: mark\n" + body);
    }

    private Action.Extension extension(String fields) {
        var skill = compile("release: [{extension: {" + fields + "}}]");
        return assertInstanceOf(Action.Extension.class, skill.release().getFirst());
    }

    private void rejects(String fields, String suffix) {
        var error = assertThrows(IllegalArgumentException.class, () -> extension(fields), fields);
        assertTrue(error.getMessage().startsWith("mark.yml:2:"), error.getMessage());
        assertTrue(error.getMessage().contains("$.release[0].extension" + suffix + ":"), error.getMessage());
    }

    @Test void compilesSignedSkillArgumentsAndLiteralOptions() {
        var minimal = extension("id: demo:mark");
        assertEquals("demo:mark", minimal.id());
        assertEquals(Map.of(), minimal.args());
        assertEquals(Map.of(), minimal.options());

        var mark = extension("id: demo:mark, args: {power: '-caster.attack * skill.level', delta: -1.5}, "
                + "options: {element: frost, label: 'caster.attack', mode: 'true'}");
        var actor = UUID.randomUUID();
        assertEquals(-12, mark.args().get("power").number((id, key) -> 4, actor, actor, 3));
        assertEquals(-1.5, mark.args().get("delta").number((id, key) -> 0, actor, actor));
        assertEquals(Map.of("element", "frost", "label", "caster.attack", "mode", "true"), mark.options());
    }

    @Test void schemaErrorsPointToTheOffendingNameOrValue() {
        rejects("", ".id");
        for (String id : List.of("mark", "Demo:mark", "demo:mark:bad", "null", "1", "demo:" + "a".repeat(92)))
            rejects("id: " + id, ".id");
        rejects("id: demo:mark, id: demo:other", ".id");
        rejects("id: demo:mark, target: caster", ".target");
        for (String field : List.of("args", "options")) {
            rejects("id: demo:mark, " + field + ": []", "." + field);
            rejects("id: demo:mark, " + field + ": {bad:key: x}", "." + field + ".bad:key");
            rejects("id: demo:mark, " + field + ": {Power: x}", "." + field + ".Power");
            rejects("id: demo:mark, " + field + ": {x: 1, x: 2}", "." + field + ".x");
        }
        rejects("id: demo:mark, args: {x: 1}, options: {x: frost}", ".options.x");
        for (String value : List.of("'caster.attack *'", "target.stacks(missing)", "true", "[]"))
            rejects("id: demo:mark, args: {power: " + value + "}", ".args.power");
        for (String value : List.of("true", "5", "null", "{}", "'  '", "\"ice\\tmark\"", "\"ice\\u0080\""))
            rejects("id: demo:mark, options: {element: " + value + "}", ".options.element");
    }

    @Test void combinedLimitAndUtf16LengthAreInclusive() {
        String args = IntStream.range(0, 15).mapToObj(i -> "a" + i + ": 1").collect(Collectors.joining(", "));
        String head = "id: demo:mark, args: {" + args + "}, options: {label: '";
        String label = "🔥".repeat(64);
        assertEquals(label, extension(head + label + "'}").options().get("label"));
        rejects(head + label + "x'}", ".options.label");
        rejects(head + "fire', second: frost}", "");
    }

    @Test void checksReferencesEvenInUnreachableNestedActions() {
        var ember = new StatusCompiler().compile("ember.yml", "id: ember\nduration: 1s");
        var skill = new SkillCompiler(Map.of("ember", ember)).compile("mark.yml", """
                id: mark
                release:
                  - if: 'false'
                    then:
                      - damage:
                          amount: 1
                          onDamage:
                            - extension:
                                id: demo:mark
                                args: {power: 'caster.attack + target.stacks(ember) - caster.resource(mana)'}
                """);
        var branch = (Action.Branch) skill.release().getFirst();
        var damage = (Action.Damage) branch.thenActions().getFirst();
        var mark = (Action.Extension) damage.onDamage().getFirst();
        assertEquals(Set.of("ember"), mark.args().get("power").statuses());
        var resources = Map.of("mana", new ResourceDefinition(100, 100, 0));
        new SkillValidation(resources, "attack"::equals, type -> true, id -> false).check("mark.yml", skill);
        for (var validation : List.of(
                new SkillValidation(resources, key -> false, type -> true, id -> true),
                new SkillValidation(Map.of(), key -> true, type -> true, id -> true))) {
            var error = assertThrows(IllegalArgumentException.class, () -> validation.check("mark.yml", skill));
            assertTrue(error.getMessage().contains("demo:mark.args.power"), error.getMessage());
        }
    }

    @Test void immediateCallSitesRespectTargetRestrictionsAfterExpansion() {
        String fragment = "fragments: {mark: [{extension: {id: demo:mark}}]}\n";
        String call = "[{call: mark}]";
        String projectile = "{projectile: {speed: 20, range: 8, onHit: " + call + "}}";
        assertTrue(compile(fragment + "target: self\nrelease: " + call).selfTarget());
        assertTrue(compile(fragment + "target: aim\nrelease: [" + projectile + "]").aimTarget());
        assertEquals(3, compile(fragment + """
                release:
                  - chain: {maxTargets: 2, radius: 4, interval: 1t, effects: [{call: mark}]}
                  - area: {radius: 4, effects: [{call: mark}]}
                  - zone: {radius: 4, duration: 1s, interval: 1t, onPulse: [{call: mark}]}
                """).release().size());
        for (String body : List.of("target: {type: ally}\nrelease: " + call,
                "target: aim\nrelease: [" + projectile + ", {call: mark}]",
                "release: [{area: {target: party, radius: 3, effects: [{if: 'false', then: " + call + "}]}}]")) {
            var error = assertThrows(IllegalArgumentException.class, () -> compile(fragment + body));
            assertTrue(error.getMessage().contains("$.release"), error.getMessage());
        }
    }
}
