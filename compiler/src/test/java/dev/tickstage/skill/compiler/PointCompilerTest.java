package dev.tickstage.skill.compiler;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.geometry.AreaAnchor;
import dev.tickstage.skill.core.geometry.AreaTarget;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PointCompilerTest {
    private static final String FLASH = "{fx: {id: flash, at: point}}";
    private static final String AREA = "{area: {radius: 4, at: point, effects: [{damage: 2}]}}";
    private static final String ZONE = "{zone: {at: point, radius: 3, duration: 1s, interval: 1t, onEnter: [{fx: spark}]}}";
    private final SkillCompiler compiler = new SkillCompiler();

    private static Skill compile(SkillCompiler compiler, String yaml) {
        return compiler.compile("meteor.yml", "id: meteor\n" + yaml);
    }

    private static void rejects(SkillCompiler compiler, String yaml, String path) {
        var error = assertThrows(IllegalArgumentException.class, () -> compile(compiler, yaml), yaml);
        assertTrue(error.getMessage().matches("meteor.yml:[1-9][0-9]*:[1-9][0-9]* .*"), error.getMessage());
        assertTrue(error.getMessage().contains(path + ":"), error.getMessage());
    }

    @Test void pointSelectionAndPreparationAcceptExplicitWorldAnchors() {
        for (String target : List.of("point", "{type: point}")) {
            var skill = compile(compiler, "target: " + target + "\nrelease: [" + FLASH + "]");
            assertEquals(Skill.Target.POINT, skill.target());
            assertEquals(16, skill.range());
            assertEquals(Action.Fx.Anchor.POINT, ((Action.Fx) skill.release().getFirst()).at());
        }
        var skill = compile(compiler, """
                target: {type: point, range: 22.5}
                cast: {duration: 1s, fx: {id: preview, at: point}}
                release:
                  - fx: {id: trail, at: origin}
                  - delay: 3t
                  - area: {at: point, shape: cylinder, radius: 3, height: 4, effects: [{damage: 4}]}
                  - zone:
                      key: shelter
                      shape: box
                      width: 4
                      height: 2
                      depth: 4
                      at: point
                      target: party
                      duration: 2s
                      interval: 1s
                      onPulse: [{heal: {amount: 2, target: target}}]
                  - fx: {id: done, at: caster}
                """);
        assertEquals(22.5, skill.range());
        assertEquals(Action.Fx.Anchor.POINT, skill.preparation().fx().at());
        var area = (Action.Area) skill.release().get(2);
        assertEquals(AreaAnchor.POINT, area.anchor());
        assertEquals(AreaTarget.ENEMIES, area.target());
        var spec = ((Action.Zone) skill.release().get(3)).spec();
        assertEquals(AreaAnchor.POINT, spec.anchor());
        assertEquals(AreaTarget.PARTY, spec.target());
        assertEquals("shelter", spec.key());
    }

    @Test void entityDefaultsRemainUnchangedAndPointMustBeExplicit() {
        var area = AREA.replace("at: point, ", "");
        var zone = ZONE.replace("at: point, ", "");
        var skill = compile(compiler, "release: [" + area + ", " + zone + "]");
        assertEquals(AreaAnchor.TARGET, ((Action.Area) skill.release().getFirst()).anchor());
        assertEquals(AreaAnchor.CASTER, ((Action.Zone) skill.release().getLast()).spec().anchor());
        for (var action : List.of(area, zone, AREA.replace("at: point", "at: caster"),
                ZONE.replace("at: point", "at: target"), "{fx: flash}", "{damage: 1}", "{heal: 1}",
                "{repeat: {count: 1, interval: 1t, effects: [{fx: flash}]}}")) {
            rejects(compiler, "target: point\nrelease: [" + FLASH + ", " + action + "]", "$.release");
        }
        for (var action : List.of(FLASH, AREA, ZONE))
            rejects(compiler, "release: [" + action + "]", "$.release");
        rejects(compiler, "target: point\nrelease: [{delay: 1t}, {fx: {id: flash, at: caster}}]", "$.release");
    }

    @Test void fieldErrorsRetainLocations() {
        for (String range : List.of("0", "64.1", "'2'"))
            rejects(compiler, "target: {type: point, range: " + range + "}\nrelease: [" + AREA + "]", "$.target.range");
        for (String shape : List.of("cone", "sector", "capsule"))
            rejects(compiler, "target: point\nrelease: [" + AREA.replace("radius:", "shape: " + shape + ", radius:")
                    + "]", "$.release[0].area.shape");
        for (String action : List.of(AREA, ZONE, FLASH))
            rejects(compiler, "target: point\nrelease: [" + action.replace("at: point", "at: ground") + "]",
                    "$.release[0]." + action.substring(1, action.indexOf(':')) + ".at");
        rejects(compiler, "cast: {duration: 1t, fx: {id: glow, at: point}}\nrelease: [{damage: 1}]", "$.cast.fx");
        rejects(compiler, "target: point\ncast: {duration: 1t, fx: {id: glow, at: target}}\nrelease: [" + AREA + "]",
                "$.cast.fx");
        rejects(compiler, "target: point\nrelease: [" + ZONE.replace("{fx: spark}", FLASH) + "]",
                "$.release[0].zone.onEnter[0].fx");
    }

    @Test void fragmentUseCannotBypassNestedOrEntityRestrictions(@TempDir Path directory) throws IOException {
        Files.writeString(directory.resolve("flash.yml"), "id: flash\neffects: [" + FLASH + "]");
        var linked = compiler.withLibrary(directory, null);
        String local = "fragments: {preview: [{use: flash}]}\n";
        String release = "release: [{call: preview}]";
        assertTrue(compile(linked, "target: point\n" + local + release).pointTarget());
        rejects(linked, local + release, "$.release");
        rejects(linked, "target: point\nrelease: [" + AREA.replace("{damage: 2}", "{use: flash}") + "]",
                "$.release[0].area.effects[0].use");
        rejects(linked, "release: [{if: 'false', then: [" + FLASH + "]}]", "$.release[0].then[0].fx");
        rejects(linked, "release: [{repeat: {count: 1, interval: 1t, effects: [" + FLASH + "]}}]",
                "$.release[0].repeat.effects[0].fx");
    }

    @Test void passivesCannotSupplyAPoint() {
        var skill = compile(compiler, "target: point\nrelease: [" + AREA + "]");
        for (var trigger : List.of("melee_hit", "damaged")) {
            String yaml = "- {id: rain, trigger: " + trigger + ", skill: meteor}";
            var error = assertThrows(IllegalArgumentException.class,
                    () -> new PassiveCompiler().compile("passives.yml", yaml, Map.of("meteor", skill)));
            assertTrue(error.getMessage().contains("$[0].skill: passive cannot trigger a point skill"), error.getMessage());
        }
    }
}
