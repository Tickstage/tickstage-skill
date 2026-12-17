package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.SkillCompiler;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ZoneIntegrationTest {
    @Test void zoneLivesBeyondReleaseAndTracksEntryExitPulsesAndExpiry() {
        var skill = new SkillCompiler().compile("field", """
                id: field
                release:
                  - zone:
                      duration: 6t
                      interval: 2t
                      radius: 3
                      onEnter: [{damage: 1}]
                      onPulse: [{damage: 2}]
                      onExit: [{damage: 3}]
                      onExpire: [{damage: 4}]
                """);
        try (var sim = new SkillSimulation()) {
            var caster = sim.spawn("blue", 50, 0, 0, 0);
            var enemy = sim.spawn("red", 50, 1, 0, 0);
            sim.engine().cast(caster, enemy, skill);
            assertEquals(0, sim.engine().activeCasts());
            assertEquals(1, sim.engine().activeZones());
            assertEquals(49, sim.health(enemy));
            sim.move(enemy, 6, 0, 0);
            sim.advance(2);
            assertEquals(46, sim.health(enemy));
            sim.move(caster, 5, 0, 0);
            sim.advance(2);
            assertEquals(43, sim.health(enemy));
            sim.advance(2);
            assertEquals(37, sim.health(enemy));
            assertEquals(0, sim.engine().activeZones());
            assertTrue(sim.errors().isEmpty());
        }
    }
}
