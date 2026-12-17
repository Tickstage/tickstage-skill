package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.SkillCompiler;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class AnchorsTest {
    @Test void chainCanTargetTheCasterThePreviousHopOrTheCurrentVictim() {
        var skill = new SkillCompiler().compile("test", """
                id: lightning
                release:
                  - chain:
                      radius: 4
                      interval: 1t
                      maxTargets: 2
                      effects:
                        - fx: {id: charge, at: caster}
                        - fx: {id: spark, at: origin}
                        - fx: hit
                """);
        try (var sim = new SkillSimulation()) {
            var a = sim.spawn("a", 20, 0,0,0);
            var b = sim.spawn("b", 20, 2,0,0);
            var c = sim.spawn("b", 20, 4,0,0);
            sim.engine().cast(a, b, skill);
            sim.advance(1);
            assertEquals(List.of(a, a, b, a, b, c),
                    sim.effects().stream().map(SkillSimulation.Fx::target).toList());
        }
    }
}
