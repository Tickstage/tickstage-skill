package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.core.*;
import dev.tickstage.skill.core.projectile.Aabb;
import dev.tickstage.skill.core.projectile.Vec3;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static dev.tickstage.skill.simulation.SkillSimulation.Role.*;
import static org.junit.jupiter.api.Assertions.*;

class MobDisplacementTest {
    private final SkillSimulation sim = SkillSimulation.builtin(14);
    private final SkillEngine engine = sim.engine();
    private final UUID owner = sim.spawn("red", 100, 40, 0, 1, 0);
    private final UUID victim = sim.spawn("blue", 100, 6, 1, 0);
    private final AtomicBoolean allowed = new AtomicBoolean(true);

    MobDisplacementTest() {
        sim.setRole(owner, MONSTER);
        sim.setRole(victim, PLAYER);
        sim.setHitbox(victim, .6, 1.8);
    }

    @AfterEach void close() {
        sim.close();
        assertTrue(sim.errors().isEmpty(), sim.errors()::toString);
    }

    private CastHandle run(String effects) {
        var skill = new SkillCompiler().compile("wave", """
                id: test:wave
                target: self
                release:
                  - area:
                      at: caster
                      target: mob_players
                      radius: 12
                      effects: %s
                """.formatted(effects));
        assertEquals(CastResult.ACCEPTED, engine.castChecked(owner, null, skill, 1, () -> true,
                id -> allowed.get() && id.equals(victim)));
        return engine.lastCast(owner);
    }

    @Test void scopedMovementOutlivesCastButNeverTheRecipientsPermission() {
        var first = run("[{pull: 4}]");
        assertEquals(CastStatus.Phase.ENDED, engine.status(first).phase());
        assertEquals(1, engine.status(first).residuals());
        sim.advance(2);
        assertEquals(4, sim.position(victim).x());
        allowed.set(false);
        sim.advance(1);
        allowed.set(true);
        sim.advance(3);
        assertEquals(4, sim.position(victim).x());
        assertEquals(0, engine.activeMotions());
        var next = run("[{knockback: 4}]");
        assertFalse(engine.clearCast(first));
        sim.advance(1);
        assertEquals(5, sim.position(victim).x());
        assertTrue(engine.clearCast(next));
        sim.advance(5);
        assertEquals(5, sim.position(victim).x());
    }

    @Test void absorbedOrImmuneDamageCannotTriggerFollowupsButIndependentPullWorks() {
        String hit = "{damage: {amount: 20, lifeSteal: 0.5, onDamage: [{knockback: 4}]}}";
        sim.setAttribute(victim, "damage_reduction", 1);
        run("[" + hit + "]");
        assertEquals(0, engine.activeMotions());
        assertEquals(40, sim.health(owner));
        run("[" + hit + ", {pull: 4}]");
        sim.advance(4);
        assertEquals(2, sim.position(victim).x());
        sim.setAttribute(victim, "damage_reduction", .6);
        run("[" + hit + "]");
        sim.advance(4);
        assertEquals(6, sim.position(victim).x());
        assertEquals(92, sim.health(victim));
        assertEquals(44, sim.health(owner));
        allowed.set(false);
        run("[{pull: 4}]");
        assertEquals(0, engine.activeMotions());
    }

    @Test void zoneRechecksOnEveryStepAndRetirementClearsBoth() {
        sim.projectileWorld().addObstacle(new Aabb(new Vec3(-20,-1,-20), new Vec3(20,0,20)));
        sim.face(owner, 6,-1,0);
        var point = sim.pickGround(owner, 12).orElseThrow();
        var skill = new SkillCompiler().compile("zone", """
                id: test:zone
                target: point
                release:
                  - zone:
                      at: point
                      target: mob_players
                      duration: 1s
                      interval: 4t
                      radius: 5
                      onEnter: [{pull: 4}]
                      onPulse: [{knockback: 4}]
                """);
        assertEquals(CastResult.ACCEPTED, engine.trigger(owner, null, point, skill, 1, () -> true, id -> allowed.get()));
        sim.advance(1);
        assertEquals(5, sim.position(victim).x());
        allowed.set(false);
        sim.advance(2);
        assertEquals(0, engine.activeMotions());
        allowed.set(true);
        sim.advance(2);
        assertEquals(6, sim.position(victim).x());
        assertEquals(2, engine.retireSkills(Set.of(skill.id())));
        sim.advance(25);
        assertEquals(6, sim.position(victim).x());
    }

    @Test void fourthTickOwnerRevocationStopsBothTriggerPathsAndLaterZonePulses() {
        sim.projectileWorld().addObstacle(new Aabb(new Vec3(-20,-1,-20), new Vec3(20,0,20)));
        var ownerPermit = new AtomicBoolean(true);
        for (boolean zone : new boolean[]{false, true}) {
            ownerPermit.set(true);
            sim.move(victim, 6, 1, 0);
            sim.face(owner, 6, -1, 0);
            var point = zone ? sim.pickGround(owner, 12).orElseThrow() : null;
            var skill = new SkillCompiler().compile("wave", zone ? """
                    id: test:pool
                    target: point
                    release:
                      - zone:
                          at: point
                          target: mob_players
                          duration: 20t
                          interval: 4t
                          radius: 8
                          onEnter: [{pull: 4}]
                          onPulse: [{pull: 4}]
                    """ : """
                    id: test:wave
                    target: self
                    release: [{area: {at: caster, target: mob_players, radius: 10, effects: [{pull: 4}]}}]
                    """);
            assertEquals(CastResult.ACCEPTED, engine.trigger(owner, null, point, skill, 1, ownerPermit::get, victim::equals));
            sim.advance(3);
            assertEquals(3, sim.position(victim).x());
            ownerPermit.set(false);
            sim.advance(5);
            assertEquals(3, sim.position(victim).x());
            assertEquals(0, engine.activeMotions());
            engine.resetEncounter(owner);
        }
    }

    @Test void sweptBodyCannotCrossWallsOrResumeAfterDetachOrReset() {
        sim.projectileWorld().addObstacle(new Aabb(new Vec3(7.2, .4, .15), new Vec3(7.3, 2, .5)));
        run("[{knockback: 4}]");
        sim.advance(4);
        assertEquals(6, sim.position(victim).x());
        for (var actor : Set.of(victim, owner)) {
            run("[{pull: 4}]");
            assertEquals(1, engine.activeMotions());
            engine.detach(actor);
            sim.advance(1);
            assertEquals(6, sim.position(victim).x());
        }
        run("[{pull: 4}]");
        engine.resetEncounter(owner);
        assertEquals(0, engine.activeMotions());
        run("[{pull: 4}]");
        sim.setRole(victim, OTHER);
        sim.advance(1);
        assertEquals(0, engine.activeMotions());
        assertEquals(6, sim.position(victim).x());
    }
}
