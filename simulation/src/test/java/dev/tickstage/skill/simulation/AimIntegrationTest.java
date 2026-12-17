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

    @Test void twoDirectedSweepsSampleNewFacingAndIgnoreBlockedEnemies() {
        var sweep = compiler.compile("arc", """
                id: arc
                target: aim
                fragments:
                  slash:
                    - area:
                        at: caster
                        shape: sector
                        radius: 5
                        height: 3
                        angle: 90
                        effects: [{damage: 3}]
                release: [{call: slash}, {delay: 2t}, {call: slash}]
                """);
        var blocked = sim.spawn("red", 20, 3, 0, 0);
        var front = sim.spawn("red", 20, 3, 0, 2);
        var rear = sim.spawn("red", 20, -2, 0, 0);
        var ally = sim.spawn("a", 20, 2, 0, 1);
        sim.projectileWorld().addObstacle(new Aabb(new Vec3(1, -1, -.1), new Vec3(1.1, 1, .1)));
        assertEquals(ACCEPTED, sim.engine().cast(caster, null, sweep));
        assertEquals(17, sim.health(front));
        assertEquals(20, sim.health(rear));
        sim.face(caster, -1, 0, 0);
        sim.advance(2);
        assertEquals(17, sim.health(rear));
        assertEquals(20, sim.health(ally));
        assertEquals(20, sim.health(blocked));
        assertEquals(0, sim.engine().activeProjectiles());
        assertTrue(sim.errors().isEmpty());
    }

    @Test void freeDashLocksHorizontalHeadingAndNeverJumpsAcrossAWall() {
        var step = compiler.compile("step", """
                id: step
                target: aim
                cost: {mana: 8}
                cooldown: 5t
                release: [{dash: {distance: 5, duration: 4t, easing: easeOut}}]
                """);
        sim.face(caster, 0, 1, 0);
        assertEquals(INVALID_TARGET, sim.engine().cast(caster, null, step));
        assertEquals(30, sim.engine().balance(caster, "mana"));
        assertEquals(0, sim.engine().cooldownRemaining(caster, "step"));
        sim.face(caster, 3, -9, 4);
        assertEquals(ACCEPTED, sim.engine().cast(caster, null, step));
        sim.face(caster, -1, 0, 0);
        sim.advance(5);
        assertEquals(3, sim.point(caster).x(), 1e-10);
        assertEquals(4, sim.point(caster).z(), 1e-10);
        assertEquals(0, sim.point(caster).y());
        assertEquals(22, sim.engine().balance(caster, "mana"));
        assertEquals(4, sim.motionWorld().steps());
        assertEquals(5, sim.motionWorld().distance(), 1e-10);
        sim.projectileWorld().addObstacle(new Aabb(new Vec3(1.9, -1, 3), new Vec3(2, 1, 5)));
        assertEquals(ACCEPTED, sim.engine().cast(caster, null, step));
        sim.advance(4);
        assertEquals(3, sim.point(caster).x(), 1e-10);
        assertEquals(4, sim.motionWorld().steps());
        assertEquals(5, sim.motionWorld().distance(), 1e-10);
        assertEquals(0, sim.engine().activeMotions());
        assertTrue(sim.errors().isEmpty());
    }

    @Test void newlyAppliedRootStopsAnAimedDashAndPreventsASecondDebit() {
        var root = new dev.tickstage.skill.compiler.StatusCompiler()
                .compile("root", "id: root\nduration: 10t\ncontrols: [root]");
        var enemy = sim.spawn("enemy", 20, 6, 0, 0);
        var bind = new SkillCompiler(Map.of("root", root)).compile("bind", "id: bind\nrelease: [{status: root}]");
        var step = compiler.compile("step", """
                id: step
                target: aim
                cost: {mana: 8}
                release: [{dash: {distance: 8, duration: 4t}}]
                """);
        assertEquals(ACCEPTED, sim.engine().cast(caster, null, step));
        sim.advance(1);
        assertEquals(ACCEPTED, sim.engine().cast(enemy, caster, bind));
        assertEquals(0, sim.engine().activeMotions());
        assertEquals(CONTROLLED, sim.engine().cast(caster, null, step));
        assertEquals(22, sim.engine().balance(caster, "mana"));
        sim.advance(4);
        assertEquals(2, sim.point(caster).x(), 1e-10);
    }

    @Test void verticalConeCanHealTeammatesWithoutSelectingOpponents() {
        var skill = compiler.compile("beam", """
                id: beam
                target: aim
                release:
                  - area:
                      shape: cone
                      length: 6
                      radius: 2
                      at: caster
                      target: allies
                      effects: [{heal: {target: target, amount: 5}}]
                """);
        var above = sim.spawn("a", 20, 5, 0, 4, 0);
        var below = sim.spawn("a", 20, 5, 0, -4, 0);
        var opponent = sim.spawn("red", 20, 5, 0, 3, 0);
        sim.face(caster, 0, 1, 0);
        assertEquals(ACCEPTED, sim.engine().cast(caster, null, skill));
        assertEquals(10, sim.health(above));
        assertEquals(5, sim.health(below));
        assertEquals(5, sim.health(opponent));
        assertTrue(sim.errors().isEmpty());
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
