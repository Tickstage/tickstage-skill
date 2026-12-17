package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.core.DamageRequest;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DamageFollowupTest {
    @Test void healsFromActualHealthLossAndSkipsImmuneHits() {
        var skill = new SkillCompiler().compile("drain", """
                id: drain
                release:
                  - damage:
                      amount: 12
                      lifeSteal: 0.5
                      onDamage: [{fx: lightning_arc}]
                """);
        try (var sim = SkillSimulation.builtin(18)) {
            var actor = sim.spawn("blue", 20, 0, 0, 0);
            var target = sim.spawn("red", 16, 1, 0, 0);
            sim.damage(new DamageRequest(target, actor, "hit", 15, "physical"));
            sim.setAttribute(target, "damage_reduction", 1);
            sim.engine().cast(actor, target, skill);
            assertEquals(5, sim.health(actor));
            assertEquals(16, sim.health(target));
            assertTrue(sim.effects().isEmpty());
            sim.setAttribute(target, "damage_reduction", 0);
            sim.engine().cast(actor, target, skill);
            assertEquals(11, sim.health(actor));
            assertEquals(4, sim.health(target));
            assertEquals(1, sim.effects().size());
            sim.engine().cast(actor, target, skill);
            assertEquals(13, sim.health(actor));
            assertEquals(0, sim.health(target));
            assertTrue(sim.errors().isEmpty());
        }
    }
}
