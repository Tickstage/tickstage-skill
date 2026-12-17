package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.projectile.Aabb;
import dev.tickstage.skill.core.projectile.Vec3;
import dev.tickstage.skill.core.resource.ResourceDefinition;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static dev.tickstage.skill.core.CastResult.*;
import static org.junit.jupiter.api.Assertions.*;

class AimIntegrationTest {
    private final SkillSimulation sim = new SkillSimulation(Map.of("mana", new ResourceDefinition(30, 30, 0)));
    private final UUID caster = sim.spawn("a", 20, 0, 0, 0);
    private final SkillCompiler compiler = new SkillCompiler();
    private final Skill bolt = compiler.compile("bolt", """
            id: bolt
            target: aim
            cost: {mana: 5}
            cooldown: 5t
            release:
              - fx: {id: spark, at: caster}
              - projectile: {speed: 80, range: 10, onHit: [{damage: 4}, {fx: impact}]}
            """);

    @Test void firingIntoEmptySpaceCommitsOnceWithoutCreatingATarget() {
        var engine = sim.engine();
        assertEquals(INVALID_TARGET, engine.cast(caster, caster, bolt));
        assertEquals(30, engine.balance(caster, "mana"));
        assertEquals(ACCEPTED, engine.cast(caster, null, bolt));
        assertEquals(COOLDOWN, engine.cast(caster, null, bolt));
        assertEquals(25, engine.balance(caster, "mana"));
        assertEquals(1, engine.activeProjectiles());
        sim.advance(3);
        assertEquals(0, engine.activeProjectiles());
        assertEquals(1, sim.effects().size());
        assertEquals(caster, sim.effects().getFirst().target());
        assertEquals(new Vec3(10, 0, 0), sim.projectileWorld().trails().getLast().to());
        assertTrue(sim.hits().isEmpty());
        assertTrue(sim.errors().isEmpty());
    }

    @Test void firstSweptSegmentChecksTerrainAndOnlyRealContactsReceiveEffects() {
        var friend = sim.spawn("a", 20, 1, 0, 0);
        var victim = sim.spawn("b", 20, 3, 0, 0);
        sim.projectileWorld().addObstacle(new Aabb(new Vec3(.1, -1, -1), new Vec3(.2, 1, 1)));
        assertEquals(ACCEPTED, sim.engine().cast(caster, null, bolt));
        sim.advance(5);
        assertTrue(sim.hits().isEmpty());
        sim.projectileWorld().clearObstacles();
        assertEquals(ACCEPTED, sim.engine().cast(caster, null, bolt));
        sim.face(caster, 0, 1, 0);
        sim.advance(1);
        assertEquals(16, sim.health(victim));
        assertEquals(20, sim.health(friend));
        assertEquals(victim, sim.effects().getLast().target());
        assertEquals(1, sim.hits().size());
    }

    @Test void chargeUsesReleasePoseAndEachLaterBurstTakesAFreshSnapshot() {
        var skill = compiler.compile("volley", """
                id: volley
                target: aim
                maxLevel: 4
                cast: {duration: 2t}
                charge: {max: 3t, maxScale: 2}
                release:
                  - repeat:
                      count: 2
                      interval: 2t
                      effects:
                        - projectile: {range: 10, speed: 80, onHit: [{damage: skill.level}]}
                """);
        var side = sim.spawn("b", 20, 0, 0, 3);
        var up = sim.spawn("b", 20, 1, 3, 0);
        var front = sim.spawn("b", 20, 3, 0, 0);
        assertEquals(ACCEPTED, sim.engine().cast(caster, null, skill, 4));
        sim.advance(4);
        sim.face(caster, 0, 0, 1);
        sim.advance(1);
        sim.move(caster, 1, 0, 0);
        sim.face(caster, 0, 1, 0);
        sim.advance(4);
        assertEquals(12, sim.health(side));
        assertEquals(12, sim.health(up));
        assertEquals(20, sim.health(front));
        assertTrue(sim.errors().isEmpty());
    }
}
