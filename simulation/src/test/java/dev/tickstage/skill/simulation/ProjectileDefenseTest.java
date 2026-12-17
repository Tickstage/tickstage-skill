package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.compiler.StatusCompiler;
import dev.tickstage.skill.core.Skill;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static dev.tickstage.skill.core.CastResult.ACCEPTED;
import static org.junit.jupiter.api.Assertions.*;

class ProjectileDefenseTest {
    private final SkillSimulation sim = new SkillSimulation();
    private final UUID a = sim.spawn("a", 100, 0, 0, 0);
    private final UUID b = sim.spawn("b", 100, 4, 0, 0);
    private final Skill bolt = new SkillCompiler().compile("bolt", """
            id: bolt
            maxLevel: 5
            release:
              - projectile:
                  speed: 160
                  range: 12
                  onHit: [{damage: "caster.attack + skill.level"}, {fx: spark}]
            """);

    private void shield(UUID actor, String flag, int ticks) {
        var status = new StatusCompiler().compile(flag,
                "id: " + flag + "\nduration: " + ticks + "t\ncontrols: [" + flag + "]");
        var skill = new SkillCompiler(Map.of(flag, status)).compile("guard",
                "id: guard\ntarget: self\nrelease: [{status: " + flag + "}]");
        assertEquals(ACCEPTED, sim.engine().cast(actor, null, skill));
    }

    @Test void reflectionWinsOverBlockAndUsesDefenderStatsWithOriginalSkillLevel() {
        sim.setAttribute(a, "attack", 1);
        sim.setAttribute(b, "attack", 10);
        assertEquals(ACCEPTED, sim.engine().cast(a, b, bolt, 3));
        shield(b, "block_projectiles", 10);
        shield(b, "reflect_projectiles", 5);
        sim.advance(1);
        assertTrue(sim.hits().isEmpty());
        assertTrue(sim.effects().isEmpty());
        assertEquals(1, sim.engine().activeProjectiles());
        sim.advance(1);
        assertEquals(b, sim.hits().getFirst().request().caster());
        assertEquals(87, sim.health(a));
        assertEquals(100, sim.health(b));
        assertEquals(a, sim.effects().getFirst().target());
        assertTrue(sim.errors().isEmpty());
    }

    @Test void blockingCancelsEffectsAndExpiryRestoresHits() {
        sim.setAttribute(a, "attack", 4);
        shield(b, "block_projectiles", 2);
        assertEquals(ACCEPTED, sim.engine().cast(a, b, bolt));
        sim.advance(1);
        assertEquals(0, sim.engine().activeProjectiles());
        assertTrue(sim.effects().isEmpty());
        assertEquals(ACCEPTED, sim.engine().cast(a, b, bolt));
        sim.advance(1);
        assertEquals(95, sim.health(b));
        assertEquals(0, sim.engine().activeControls());
    }

    @Test void twoReflectorsCannotBounceForever() {
        shield(a, "reflect_projectiles", 6);
        shield(b, "reflect_projectiles", 6);
        assertEquals(ACCEPTED, sim.engine().cast(a, b, bolt));
        sim.advance(2);
        assertEquals(0, sim.engine().activeProjectiles());
        assertTrue(sim.hits().isEmpty());
        assertTrue(sim.errors().isEmpty());
    }
}
