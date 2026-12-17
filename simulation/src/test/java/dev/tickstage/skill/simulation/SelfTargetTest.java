package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.core.CastResult;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SelfTargetTest {
    @Test void selfDoesNotNeedAnEnemyAndCannotBeRedirected() {
        try (var sim = new SkillSimulation()) {
            var player = sim.spawn("a", 20, 0, 0, 0);
            var skill = new SkillCompiler().compile("aura", """
                    id: aura
                    target: self
                    release:
                      - zone:
                          radius: 6
                          duration: 10t
                          interval: 5t
                          onPulse: [{damage: 3}]
                    """);
            assertEquals(CastResult.ACCEPTED, sim.engine().cast(player, null, skill));
            var enemy = sim.spawn("b", 20, 3, 0, 0);
            assertEquals(CastResult.INVALID_TARGET, sim.engine().cast(player, enemy, skill));
            sim.advance(5);
            assertEquals(17, sim.health(enemy));
            assertEquals(20, sim.health(player));
            sim.engine().detach(player);
            assertEquals(0, sim.engine().activeZones());
        }
    }

    @Test void conflictingActionsFailAtLoad() {
        assertThrows(IllegalArgumentException.class, () -> new SkillCompiler().compile("bad",
                "id: bad\ntarget: self\nrelease: [{damage: 2}]"));
    }
}
