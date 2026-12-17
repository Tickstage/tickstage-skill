package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.resource.ResourceDefinition;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static dev.tickstage.skill.core.CastResult.*;
import static org.junit.jupiter.api.Assertions.*;

class ChargeIntegrationTest {
    private final SkillSimulation sim = new SkillSimulation(Map.of("mana", new ResourceDefinition(50, 50, 0)));
    private final java.util.UUID caster = sim.spawn("a", 100, 0, 0, 0);
    private final java.util.UUID target = sim.spawn("b", 100, 4, 0, 0);
    private final Skill bolt = new SkillCompiler().compile("charge", """
            id: charge
            cost: {mana: 20}
            cast: {duration: 3t}
            charge: {min: 2t, max: 6t, maxScale: 2}
            recovery: {duration: 5t}
            release: [{damage: 10}]
            """);

    @Test void preparationFxDefaultsToCasterAndAcceptsExplicitTarget() {
        for (var value : List.of("aura", "{id: aura, at: target}")) {
            var skill = new SkillCompiler().compile("aura", """
                    id: glow
                    cast: {duration: 1t, fx: %s}
                    release: [{damage: 2}]
                    """.formatted(value));
            assertEquals(ACCEPTED, sim.engine().cast(caster, target, skill));
            assertEquals(value.equals("aura") ? caster : target, sim.effects().getLast().target());
            sim.advance(1);
        }
        var error = assertThrows(IllegalArgumentException.class, () -> new SkillCompiler().compile("instant",
                "id: glow\ncast: {fx: aura}\nrelease: [{damage: 2}]"));
        assertTrue(error.getMessage().contains("$.cast.fx"));
    }

    @Test void windupIsNotChargeAndEarlyInputDoesNotCancel() {
        var engine = sim.engine();
        assertEquals(ACCEPTED, engine.cast(caster, target, bolt));
        sim.advance(2);
        assertEquals(-1, engine.chargeTicks(caster));
        assertEquals(NOT_CHARGING, engine.release(caster));
        sim.advance(1);
        assertEquals(0, engine.chargeTicks(caster));
        assertEquals(TOO_EARLY, engine.release(caster));
        assertEquals(50, engine.balance(caster, "mana"));
        sim.advance(4);
        assertEquals(ACCEPTED, engine.release(caster));
        assertEquals(NOT_CHARGING, engine.release(caster));
        assertEquals(30, engine.balance(caster, "mana"));
        assertEquals(85, sim.health(target));
        assertEquals(0, engine.pendingTasks());
        assertEquals(RECOVERING, engine.cast(caster, target, bolt));
        sim.advance(5);
        assertEquals(1, sim.hits().size());
        assertEquals(ACCEPTED, engine.cast(caster, target, bolt));
        sim.advance(9);
        assertEquals(10, engine.balance(caster, "mana"));
        assertEquals(65, sim.health(target));
    }

    @Test void chargeCancelOrLostTargetHasNoCostOrRecovery() {
        var engine = sim.engine();
        engine.cast(caster, target, bolt);
        sim.advance(4);
        assertTrue(engine.interrupt(caster));
        assertEquals(ACCEPTED, engine.cast(caster, target, bolt));
        sim.advance(5);
        sim.move(target, 45,0,0);
        assertEquals(INVALID_TARGET, engine.release(caster));
        sim.advance(15);
        assertEquals(50, engine.balance(caster, "mana"));
        assertEquals(0, engine.recoveryRemaining(caster));
        assertTrue(sim.hits().isEmpty());
    }

    @Test void overlappingZonesRememberIndependentReleasePowerUntilExpiry() {
        var skill = new SkillCompiler().compile("field", """
                id: field
                target: self
                charge: {max: 2t, maxScale: 3}
                release:
                  - zone:
                      shape: sphere
                      radius: 5
                      duration: 2t
                      interval: 2t
                      onEnter: [{damage: 1}]
                      onPulse: [{damage: 2}]
                      onExpire: [{damage: 3}]
                """);
        var engine = sim.engine();
        assertEquals(ACCEPTED, engine.cast(caster, null, skill));
        sim.advance(2);
        assertEquals(97, sim.health(target));
        assertEquals(ACCEPTED, engine.cast(caster, null, skill));
        assertEquals(ACCEPTED, engine.release(caster));
        assertEquals(96, sim.health(target));
        assertEquals(2, engine.activeZones());
        assertEquals(0, engine.activeCasts());
        sim.advance(2);
        assertEquals(76, sim.health(target));
        assertEquals(0, engine.activeZones());
        assertTrue(sim.errors().isEmpty());
    }

    @Test void fullChargePowerIsRetainedByAnIndependentProjectile() {
        var skill = new SkillCompiler().compile("rain", """
                id: rain
                charge: {max: 1t, maxScale: 3}
                release:
                  - projectile: {speed: 20, range: 8, onHit: [{damage: 5}]}
                """);
        sim.engine().cast(caster, target, skill);
        sim.advance(1);
        assertEquals(0, sim.engine().activeCasts());
        assertEquals(1, sim.engine().activeProjectiles());
        sim.advance(4);
        assertEquals(85, sim.health(target));
    }
}
