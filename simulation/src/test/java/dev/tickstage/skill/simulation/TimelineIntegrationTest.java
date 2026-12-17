package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.SkillCompiler;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TimelineIntegrationTest {
    @Test void eachTimelineStartsAtItsOwnEntryAndSkipsCancelledFutureEvents() {
        try (var sim = new SkillSimulation()) {
            var caster = sim.spawn("blue", 20, 0,0,0);
            var target = sim.spawn("red", 20, 2,0,0);
            var spell = new SkillCompiler().compile("echo", """
                    id: echo
                    marks: {strike: 5t, echo: 10t}
                    release:
                      - delay: 2t
                      - timeline:
                          - at: echo
                            effects: [{damage: 10}]
                          - at: strike
                            effects: [{damage: 2}]
                          - at: strike
                            effects:
                              - if: "target.health == 18"
                                then: [{damage: 1}]
                    """);
            sim.engine().cast(caster, target, spell);
            sim.advance(6);
            assertEquals(20, sim.health(target));
            sim.advance(1);
            assertEquals(17, sim.health(target));
            assertTrue(sim.engine().interrupt(caster));
            sim.advance(10);
            assertEquals(17, sim.health(target));
            assertEquals(0, sim.engine().pendingTasks());
            assertTrue(sim.errors().isEmpty());
        }
    }
}
