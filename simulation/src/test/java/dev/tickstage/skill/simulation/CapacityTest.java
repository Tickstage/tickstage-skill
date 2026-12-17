package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.core.CombatLimits;
import dev.tickstage.skill.core.SkillEngine;
import dev.tickstage.skill.core.resource.ResourceDefinition;
import dev.tickstage.skill.core.resource.ResourcePool;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static dev.tickstage.skill.core.CastResult.*;
import static org.junit.jupiter.api.Assertions.*;

class CapacityTest {
    private final SkillSimulation sim = new SkillSimulation();
    private final UUID a = sim.spawn("a", 100, 0,0,0);
    private final UUID b = sim.spawn("a", 100, 1,0,0);
    private final UUID target = sim.spawn("b", 100, 10,0,0);
    private final ResourcePool mana = new ResourcePool(Map.of("mana", new ResourceDefinition(100,100,0)));
    private final SkillEngine engine = new SkillEngine(sim, mana, new CombatLimits(8, 2, 1));

    @Test void aimedVolleyRejectsTheEntireBurstBeforeReservingOrPaying() throws Exception {
        var spread = BundledSkillsTest.skills().filter(s -> s.id().equals("spread_shot")).findFirst().orElseThrow();
        assertEquals(CAPACITY, engine.cast(a, null, spread));
        assertEquals(100, engine.balance(a, "mana"));
        assertEquals(0, engine.cooldownRemaining(a, spread.id()));
        assertEquals(0, engine.activeCasts());
        assertEquals(0, engine.activeProjectiles());
        assertEquals(0, engine.pendingTasks());
        var pair = new SkillCompiler().compile("pair", """
                id: pair
                target: aim
                release:
                  - repeat:
                      count: 2
                      interval: 2t
                      effects:
                        - projectile: {speed: 20, range: 12, onHit: [{damage: 1}]}
                """);
        assertEquals(ACCEPTED, engine.cast(a, null, pair));
        assertEquals(1, engine.activeProjectiles());
        assertTrue(engine.interrupt(a));
        engine.detach(a);
        assertEquals(0, engine.activeProjectiles());
        assertEquals(ACCEPTED, engine.cast(b, null, pair));
    }

    @Test void twoShotsReserveBeforeWindupAndOnlyLiveShotsRemainAfterInterrupt() {
        var compiler = new SkillCompiler();
        var burst = compiler.compile("burst", """
                id: burst
                cost: {mana: 20}
                cooldown: 5t
                cast: {duration: 2t}
                release:
                  - repeat:
                      count: 2
                      interval: 3t
                      effects:
                        - projectile: {speed: 20, range: 12, onHit: [{damage: 1}]}
                """);
        var bolt = compiler.compile("bolt", """
                id: bolt
                release: [{projectile: {speed: 20, range: 12, onHit: [{damage: 1}]}}]
                """);
        assertEquals(ACCEPTED, engine.cast(a, target, burst));
        assertEquals(CAPACITY, engine.cast(b, target, burst));
        assertEquals(0, engine.cooldownRemaining(b, "burst"));
        assertEquals(100, engine.balance(b, "mana"));
        assertTrue(engine.interrupt(a));
        assertEquals(ACCEPTED, engine.cast(b, target, burst));
        engine.tick();
        engine.tick();
        assertEquals(1, engine.activeProjectiles());
        assertEquals(CAPACITY, engine.cast(a, target, bolt));
        assertTrue(engine.interrupt(b));
        assertEquals(ACCEPTED, engine.cast(a, target, bolt));
        assertEquals(CAPACITY, engine.cast(a, target, bolt));
        assertEquals(3, engine.capacityRejections());
        for (int i = 0; i < 12; i++) engine.tick();
        assertEquals(0, engine.activeProjectiles());
        assertEquals(ACCEPTED, engine.cast(a, target, burst));
    }

    @Test void releasedZoneOccupiesItsSlotUntilExpiry() {
        var skill = new SkillCompiler().compile("zone", """
                id: field
                release:
                  - zone: {radius: 2, duration: 1t, interval: 1t, onPulse: [{damage: 1}]}
                """);
        assertEquals(ACCEPTED, engine.cast(a, target, skill));
        assertEquals(CAPACITY, engine.cast(b, target, skill));
        engine.tick();
        assertEquals(ACCEPTED, engine.cast(b, target, skill));
    }
}
