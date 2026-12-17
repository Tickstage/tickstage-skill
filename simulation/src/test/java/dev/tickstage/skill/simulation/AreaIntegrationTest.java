package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.SkillCompiler;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AreaIntegrationTest {
    @Test void casterOrientedSectorKeepsAttackingAfterFirstEnemyDies() {
        try (var sim = new SkillSimulation()) {
            var actor = sim.spawn("blue", 20, 0,0,0);
            var first = sim.spawn("red", 1, 1,0,0);
            var second = sim.spawn("red", 20, 2,0,1);
            var behind = sim.spawn("red", 20, -1,0,0);
            var skill = new SkillCompiler().compile("sweep", """
                    id: sweep
                    release:
                      - area:
                          shape: sector
                          at: caster
                          radius: 4
                          height: 3
                          angle: 120
                          effects: [{damage: 5}]
                    """);
            sim.engine().cast(actor, first, skill);
            assertEquals(0, sim.health(first));
            assertEquals(15, sim.health(second));
            assertEquals(20, sim.health(behind));
            assertTrue(sim.errors().isEmpty());
        }
    }
}
