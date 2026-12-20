package dev.tickstage.skill.compiler;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.projectile.ProjectileSpec;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ProjectileCompilerTest {
    private final SkillCompiler compiler = new SkillCompiler();

    @Test void bindsImmediateEffectsAndAppliesDefaults() {
        var fire = new StatusCompiler().compile("fire.yml", "id: fire\nduration: 1s");
        var skill = new SkillCompiler(Map.of("fire", fire)).compile("shot.yml", """
                id: shot
                release:
                  - projectile:
                      speed: 24
                      locator: heart
                      range: 32
                      onHit: [{damage: 2}, {fx: spark}, {status: fire}, {removeStatus: fire}]
                """);
        var shot = assertInstanceOf(Action.Projectile.class, skill.release().getFirst());
        assertEquals("heart", shot.locator());
        assertEquals(new ProjectileSpec(24, 32, 60, 0, 0.2, 0), shot.spec());
        assertInstanceOf(Action.Damage.class, shot.onHit().getFirst());
        assertEquals(List.of(new Action.Fx("spark"), new Action.Status(fire, 1, false),
                new Action.RemoveStatus("fire", false)), shot.onHit().subList(1, 4));
    }

    @Test void acceptsRepeatAndUpperLimits() {
        var skill = compiler.compile("shot.yml", """
                id: shot
                release:
                  - repeat:
                      count: 2
                      interval: 1t
                      effects:
                        - projectile: {speed: 1280, range: 64, lifetime: 60m, turnRate: 180, radius: 4, pierce: 16, onHit: [{fx: hit}]}
                """);
        var repeat = assertInstanceOf(Action.Repeat.class, skill.release().getFirst());
        assertEquals(new Action.Projectile(new ProjectileSpec(1280, 64, 72000, 180, 4, 16),
                List.of(new Action.Fx("hit"))), repeat.effects().getFirst());
    }

    private void rejects(String action, String path) {
        var error = assertThrows(IllegalArgumentException.class,
                () -> compiler.compile("shot.yml", "id: shot\nrelease: [{" + action + "}]"), action);
        assertTrue(error.getMessage().contains("$.release[0]." + path + ":"), error.getMessage());
    }

    @Test void validatesRequiredFieldsAndNumericBoundsAtSource() {
        rejects("projectile: {range: 2, onHit: [{fx: hit}]}", "projectile.speed");
        rejects("projectile: {speed: 2, onHit: [{fx: hit}]}", "projectile.range");
        rejects("projectile: {speed: 2, range: 2}", "projectile.onHit");
        for (String field : List.of("speed: 0", "speed: 1280.00000000000000001", "speed: '5'",
                "range: 0", "range: 65", "lifetime: 0t", "lifetime: 0.01s", "turnRate: -1",
                "turnRate: 180.1", "radius: -0.1", "radius: 4.1", "pierce: -1", "pierce: 17",
                "pierce: 1.0", "typo: 0", "onHit: []")) {
            String key = field.split(":")[0];
            String body = field + (key.equals("speed") ? "" : ", speed: 2")
                    + (key.equals("range") ? "" : ", range: 2")
                    + (key.equals("onHit") ? "" : ", onHit: [{fx: hit}]");
            rejects("projectile: {" + body + "}", "projectile." + key);
        }
    }

    @Test void blocksRecursiveActions() {
        String projectile = "projectile: {speed: 2, range: 2, onHit: [{fx: hit}]}";
        rejects("chain: {maxTargets: 1, radius: 3, interval: 1t, effects: [{" + projectile + "}]}",
                "chain.effects[0].projectile");
        for (String nested : List.of(projectile, "repeat: {}", "chain: {}", "delay: 1t")) {
            rejects("projectile: {speed: 2, range: 2, onHit: [{" + nested + "}]}",
                    "projectile.onHit[0]." + nested.split(":")[0]);
        }
    }
}
