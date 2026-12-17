package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.core.resource.ResourceDefinition;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static dev.tickstage.skill.core.CastResult.*;
import static org.junit.jupiter.api.Assertions.*;

class ResourceIntegrationTest {
    @Test void onlyReleasePaysAndRechecksAllBalances() {
        try (var sim = new SkillSimulation(Map.of("mana", new ResourceDefinition(100, 100, 10)))) {
            var a = sim.spawn("blue", 20, 0, 0, 0);
            var b = sim.spawn("red", 20, 3, 0, 0);
            var compile = new SkillCompiler();
            var skill = compile.compile("spell", """
                    id: spell
                    cooldown: 10t
                    cost: {mana: 90}
                    cast: {duration: 2t}
                    release: [{damage: 2}]
                    """);
            var burn = compile.compile("burn", """
                    id: burn
                    release: [{resource: {id: mana, consume: 50, target: target}}]
                    """);
            var engine = sim.engine();
            assertEquals(ACCEPTED, engine.cast(a, b, skill));
            assertTrue(engine.interrupt(a));
            assertEquals(100, engine.balance(a, "mana"));
            assertEquals(ACCEPTED, engine.cast(a, b, skill));
            assertEquals(ACCEPTED, engine.cast(b, a, burn));
            sim.advance(2);
            assertEquals(20, sim.health(b));
            assertEquals(0, engine.cooldownRemaining(a, "spell"));
            assertEquals(INSUFFICIENT_RESOURCE, engine.cast(a, b, skill));
            sim.advance(78);
            assertEquals(ACCEPTED, engine.cast(a, b, skill));
            sim.advance(2);
            engine.detach(a);
            assertEquals(1, engine.balance(a, "mana"));
            assertEquals(10, engine.cooldownRemaining(a, "spell"));
            assertEquals(18, sim.health(b));
            assertTrue(sim.errors().isEmpty());
        }
    }
}
