package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.compiler.StatusCompiler;
import dev.tickstage.skill.core.resource.ResourceDefinition;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static dev.tickstage.skill.core.CastResult.*;
import static org.junit.jupiter.api.Assertions.*;

class LevelIntegrationTest {
    private final SkillSimulation sim = new SkillSimulation(Map.of("mana", new ResourceDefinition(50, 50, 0)));
    private final java.util.UUID caster = sim.spawn("a", 100, 0, 0, 0);
    private final java.util.UUID target = sim.spawn("b", 100, 4, 0, 0);
    private final SkillCompiler compiler = new SkillCompiler();

    @Test void changingLevelCannotBypassCooldownOrSpendBeforeValidation() {
        var skill = compiler.compile("bolt", """
                id: bolt
                maxLevel: 5
                cooldown: 3t
                cost: {mana: 10}
                release:
                  - if: "skill.level >= 3"
                    then: [{damage: "skill.level * 2"}]
                    else: [{damage: skill.level}]
                """);
        var engine = sim.engine();
        for (int invalid : new int[]{0, -1, 6, 1001})
            assertThrows(IllegalArgumentException.class, () -> engine.cast(caster, target, skill, invalid));
        assertEquals(50, engine.balance(caster, "mana"));
        assertEquals(0, engine.activeCasts());
        assertEquals(ACCEPTED, engine.cast(caster, target, skill));
        assertEquals(99, sim.health(target));
        assertEquals(COOLDOWN, engine.cast(caster, target, skill, 5));
        sim.advance(3);
        assertEquals(ACCEPTED, engine.cast(caster, target, skill, 5));
        assertEquals(89, sim.health(target));
        assertEquals(30, engine.balance(caster, "mana"));
    }

    @Test void chargeAndLevelStayWithDetachedEffectsWhenTheNextCastStarts() {
        var skill = compiler.compile("burst", """
                id: burst
                maxLevel: 5
                charge: {max: 1t, maxScale: 2}
                release:
                  - delay: 1t
                  - projectile:
                      speed: 20
                      range: 8
                      onHit: [{damage: {amount: skill.level, onDamage: [{damage: skill.level}]}}]
                  - zone:
                      shape: sphere
                      radius: 5
                      duration: 2t
                      interval: 2t
                      onExpire: [{damage: skill.level}]
                """);
        var engine = sim.engine();
        assertEquals(ACCEPTED, engine.cast(caster, target, skill, 4));
        sim.advance(2);
        assertEquals(0, engine.activeCasts());
        assertEquals(1, engine.activeProjectiles());
        assertEquals(1, engine.activeZones());
        assertEquals(ACCEPTED, engine.cast(caster, target, skill, 2));
        assertEquals(ACCEPTED, engine.release(caster));
        sim.advance(8);
        assertTrue(sim.errors().isEmpty(), () -> sim.errors().toString());
        assertEquals(70, sim.health(target));
        assertEquals(List.of(2d, 2d, 2d, 8d, 8d, 8d),
                sim.hits().stream().map(SkillSimulation.Hit::healthLost).sorted().toList());
    }

    @Test void levelBelongsToTheSkillAndNeverLeaksIntoIndependentStatusPulses() {
        for (String invalid : List.of("0", "1.5", "1001", "false")) {
            var error = assertThrows(IllegalArgumentException.class, () -> compiler.compile("bad",
                    "id: bolt\nmaxLevel: " + invalid + "\nrelease: [{damage: 1}]"));
            assertTrue(error.getMessage().contains("$.maxLevel"));
        }
        assertEquals(1, compiler.compile("one", "id: one\nrelease: [{damage: 1}]").maxLevel());
        assertEquals(1000, compiler.compile("max", "id: max\nmaxLevel: 1000\nrelease: [{heal: skill.level}]").maxLevel());
        assertThrows(IllegalArgumentException.class, () -> new StatusCompiler().compile("status",
                "id: burn\nduration: 5s\npulse: {interval: 1s, damage: skill.level}"));
    }
}
