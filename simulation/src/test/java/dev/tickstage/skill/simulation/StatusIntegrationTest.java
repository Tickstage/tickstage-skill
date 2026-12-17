package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.compiler.StatusCompiler;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class StatusIntegrationTest {
    @Test void sourcesStackIndependentlyAndDetachRestoresBase() {
        try (var sim = new SkillSimulation()) {
            var a = sim.spawn("blue", 100, 0, 0, 0);
            var b = sim.spawn("blue", 100, 1, 0, 0);
            var target = sim.spawn("red", 100, 2, 0, 0);
            sim.setAttribute(target, "attack", 5);
            var mark = new StatusCompiler().compile("mark", """
                    id: mark
                    duration: 4t
                    maxStacks: 2
                    modifiers: [{attribute: attack, add: 2}]
                    pulse: {interval: 2t, damage: 1}
                    onFull: {damage: 3}
                    """);
            var compiler = new SkillCompiler(Map.of("mark", mark));
            var skill = compiler.compile("spell", "id: spell\nrelease: [{status: mark}]");
            var engine = sim.engine();
            engine.cast(a, target, skill);
            engine.cast(b, target, skill);
            engine.cast(a, target, skill);
            assertEquals(2, engine.activeStatuses());
            assertEquals(11, engine.attributes().get(target, "attack"));
            assertEquals(97, sim.health(target));
            sim.advance(2);
            assertEquals(94, sim.health(target));
            engine.detach(a);
            assertEquals(7, engine.attributes().get(target, "attack"));
            sim.advance(2);
            assertEquals(93, sim.health(target));
            assertEquals(5, engine.attributes().get(target, "attack"));
            assertEquals(0, engine.activeStatuses());
            assertTrue(sim.errors().isEmpty());
        }
    }
}
