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

class AimCompilerTest {
    private static final String SHOT = "{projectile: {speed: 24, range: 48, onHit: [{damage: 2}]}}";
    private final SkillCompiler compiler = new SkillCompiler();

    private static Skill compile(SkillCompiler compiler, String yaml) {
        return compiler.compile("aim.yml", "id: shot\n" + yaml);
    }

    private static void rejects(SkillCompiler compiler, String yaml, String path) {
        var error = assertThrows(IllegalArgumentException.class, () -> compile(compiler, yaml), yaml);
        assertTrue(error.getMessage().matches("aim.yml:[1-9][0-9]*:[1-9][0-9]* .*"), error.getMessage());
        assertTrue(error.getMessage().contains(path + ":"), error.getMessage());
    }

    @Test void aimAllowsLaunchSequencesAndFullHitEffects() {
        var root = new StatusCompiler().compile("root.yml", "id: root\nduration: 1s\ncontrols: [root]");
        var skill = compile(new SkillCompiler(Map.of("root", root)), """
                target: aim
                cast: {duration: 1t, fx: ready}
                marks: {fire: 2t}
                fragments:
                  shot:
                    - projectile:
                        speed: 24
                        range: 48
                        yaw: -22.5
                        pitch: 6.25
                        onHit: [{damage: 2}, {status: root}, {heal: 1}, {knockback: 2}, {fx: hit}]
                release:
                  - fx: {id: draw, at: caster}
                  - delay: 2t
                  - repeat: {count: 2, interval: 1t, effects: [{fx: {id: flash, at: origin}}, {call: shot}]}
                  - timeline: [{at: fire, effects: [{call: shot}]}]
                """);
        assertEquals(Skill.Target.AIM, skill.target());
        assertTrue(skill.aimTarget());
        assertFalse(skill.selfTarget());
        assertFalse(skill.allyTarget());
        var repeat = assertInstanceOf(Action.Repeat.class, skill.release().get(2));
        var projectile = assertInstanceOf(Action.Projectile.class, repeat.effects().getLast());
        assertEquals(48, projectile.spec().range());
        assertEquals(5, projectile.onHit().size());
        assertEquals(new Action.Projectile(projectile.spec(), projectile.onHit(), -22.5, 6.25), projectile);
        assertInstanceOf(Action.Projectile.class, skill.release().getLast());
    }

    @Test void freeDashWorksAtReleaseAndInTimelineButNeedsAScheduledStep() {
        for (var body : List.of("dash: 3", "timeline: [{at: 1t, effects: [{dash: 4}]}]"))
            assertTrue(compile(compiler, "target: aim\nrelease: [{" + body + "}]").aimTarget());
        rejects(compiler, "target: aim\nrelease: [{repeat: {count: 2, interval: 1t, effects: [{dash: 1}]}}]",
                "$.release[0].repeat.effects[0].dash");
    }

    @Test void aimMustBeAScalarAndPerformAnAimedAction() {
        rejects(compiler, "target: {type: aim, range: 30}\nrelease: [" + SHOT + "]", "$.target.type");
        rejects(compiler, "target: AIM\nrelease: [" + SHOT + "]", "$.target");
        rejects(compiler, "target: aim\nrelease: [{fx: {id: glow, at: caster}}, {delay: 1t}]", "$.release");
        assertTrue(compile(compiler, "target: aim\nrelease: [" + SHOT + "]").aimTarget());
    }

    @Test void preparationFxMustHaveAnAvailableAnchor() {
        String preparation = "target: aim\ncast: {duration: 1t, fx: {id: flash, at: %s}}\nrelease: [" + SHOT + "]";
        rejects(compiler, preparation.formatted("target"), "$.cast.fx");
        for (var anchor : List.of("caster", "origin"))
            assertTrue(compile(compiler, preparation.formatted(anchor)).aimTarget());
    }

    @Test void rejectsPreHitEffectsAndTrackingEvenThroughLocalCalls() {
        for (String effect : List.of("damage: 1", "heal: 1", "knockback: 1", "fx: impact",
                "fx: {id: spark, at: target}", "resource: {id: mana, add: 1}",
                "if: 'false', then: [{damage: 1}]", "repeat: {count: 1, interval: 2t, effects: [{heal: 1}]}",
                "projectile: {speed: 2, range: 2, turnRate: 0.1, onHit: [{fx: spark}]}")) {
            rejects(compiler, "target: aim\nfragments: {bad: [{" + effect + "}]}\nrelease: [{call: bad}, " + SHOT + "]",
                    "$.release");
        }
    }

    @Test void decimalOffsetsAreStrictAndOnlyAimSkillsMayUseNonzeroAngles() {
        for (int sign : new int[]{-1, 1}) {
            String shot = SHOT.replace("speed:", "yaw: " + (sign * 180) + ", pitch: " + (sign * 90) + ", speed:");
            assertDoesNotThrow(() -> compile(compiler, "target: aim\nrelease: [" + shot + "]"));
        }
        for (String angle : List.of("yaw: 180.00000000000000001", "yaw: -181", "yaw: .nan",
                "pitch: -90.0000000000000001", "pitch: 91", "pitch: .inf", "yaw: '10'", "yaw: true",
                "pitch: null", "yaw: 5, yaw: 1", "pitch: 0." + "0".repeat(350) + "1")) {
            String shot = SHOT.replace("speed:", angle + ", speed:");
            rejects(compiler, "target: aim\nrelease: [" + shot + "]", "$.release[0].projectile." + angle.split(":")[0]);
        }
        for (String angle : List.of("yaw: 1", "pitch: -0.125")) {
            String shot = SHOT.replace("speed:", angle + ", speed:");
            rejects(compiler, "release: [" + shot + "]", "$.release");
            rejects(compiler, "fragments: {shot: [" + shot + "]}\nrelease: "
                    + "[{repeat: {count: 2, interval: 1t, effects: [{call: shot}]}}]", "$.release");
        }
        var straight = SHOT.replace("speed:", "yaw: 0, pitch: -0.0, speed:");
        assertDoesNotThrow(() -> compile(compiler, "release: [" + straight + "]"));
    }

    @Test void sharedFragmentsCheckOffsetsAtTheReceivingSkillAndStillValidateHitAssets(@TempDir Path dir)
            throws IOException {
        Files.writeString(dir.resolve("launch.yml"), """
                id: launch
                effects: [{projectile: {speed: 20, range: 12, yaw: -15, onHit: [{fx: hit}]}}]
                """);
        Files.writeString(dir.resolve("wrap.yml"), "id: wrap\neffects: [{use: launch}]");
        var invalidAsset = assertThrows(IllegalArgumentException.class,
                () -> compiler.withLibrary(dir, SkillValidation.effectsOnly(id -> false)));
        assertTrue(invalidAsset.getMessage().contains("launch.yml:"), invalidAsset.getMessage());
        assertTrue(invalidAsset.getMessage().contains("hit"), invalidAsset.getMessage());
        var linked = compiler.withLibrary(dir, SkillValidation.effectsOnly("hit"::equals));
        String release = "release: [{timeline: [{at: 0t, effects: [{use: wrap}]}]}]";
        assertTrue(compile(linked, "target: aim\n" + release).aimTarget());
        rejects(linked, "target: {type: enemy}\n" + release, "$.release");
        Files.writeString(dir.resolve("launch.yml"), "id: launch\neffects: [" + SHOT.replace("speed:", "pitch: -91, speed:") + "]");
        var invalidPitch = assertThrows(IllegalArgumentException.class, () -> compiler.withLibrary(dir, null));
        assertTrue(invalidPitch.getMessage().contains("$.effects[0].projectile.pitch:"), invalidPitch.getMessage());
    }

    @Test void passiveTriggersCannotAim() {
        var skill = compile(compiler, "target: aim\nrelease: [" + SHOT + "]");
        for (String trigger : List.of("melee_hit", "damaged")) {
            var error = assertThrows(IllegalArgumentException.class, () -> new PassiveCompiler().compile(
                    "passive.yml", "- {id: test, trigger: " + trigger + ", skill: shot}", Map.of("shot", skill)));
            assertTrue(error.getMessage().contains("$[0].skill: passive cannot trigger an aim skill"), error.getMessage());
        }
    }
}
