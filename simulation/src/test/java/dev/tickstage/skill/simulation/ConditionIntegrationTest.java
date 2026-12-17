package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.SkillCompiler;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ConditionIntegrationTest {
    @Test void conditionalHitsUseEachTargetsLiveHealth() {
        try (var sim = new SkillSimulation()) {
            var caster = sim.spawn("blue", 20, 0,0,0);
            var first = sim.spawn("red", 20, 2,0,0);
            var second = sim.spawn("red", 40, 3,0,0);
            var spell = new SkillCompiler().compile("finisher", """
                    id: finisher
                    release:
                      - area:
                          radius: 4
                          effects:
                            - damage: 10
                            - if: "target.health <= target.max_health * 0.5"
                              then: [{damage: 5}]
                              else: [{damage: 1}]
                    """);
            sim.engine().cast(caster, first, spell);
            assertEquals(5, sim.health(first));
            assertEquals(29, sim.health(second));
            assertTrue(sim.errors().isEmpty());
        }
    }

    @Test void rejectsMissingOrMixedBranches() {
        for (var action : new String[]{"{if: 'true'}", "{then: [{fx: x}]}", "{if: '!', then: [{damage: 3}]}",
                "{if: 'true', then: [{damage: 2}], damage: 3}"}) {
            assertThrows(IllegalArgumentException.class,
                    () -> new SkillCompiler().compile("bad.yml", "id: bad\nrelease: [" + action + "]"));
        }
    }
}
