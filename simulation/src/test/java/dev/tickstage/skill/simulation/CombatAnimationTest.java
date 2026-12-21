package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.core.*;
import dev.tickstage.skill.core.projectile.Aabb;
import dev.tickstage.skill.core.projectile.Vec3;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CombatAnimationTest {
    final SkillSimulation sim = new SkillSimulation();
    final SkillEngine engine = sim.engine();
    final UUID actor = sim.spawn("red", 100, 0, 1, 0);
    final UUID victim = sim.spawn("blue", 100, 7, 1, 0);
    final SkillCompiler compiler = new SkillCompiler();
    boolean active;
    boolean sockets = true;
    int hit = 6;
    final Skill slash = compiler.compile("slash", """
            id: slash
            target: aim
            cast: {animation: strike, fx: {id: tickstage:wind, locator: hand}}
            cooldown: 20t
            release:
              - area: {at: caster, shape: sector, angle: 60, radius: 10, height: 4, effects: [{damage: 7}]}
            """);

    void bind() {
        sim.bindModel(actor, new SkillSimulation.Rig() {
            public CombatAnimation animation(String clip) {
                if (!"strike".equals(clip)) return null;
                return new CombatAnimation() {
                    public int releaseTick() { return 4; }
                    public int hitTick() { return hit; }
                    public int endTick() { return 9; }
                    public boolean start() { return active = true; }
                    public boolean active() { return active; }
                    public void close() { active = false; }
                };
            }
            public Vec3 locator(String name, long tick) {
                return sockets && "hand".equals(name) ? new Vec3(tick * .25, 1, 0) : null;
            }
        });
    }

    @Test void releaseHitAndEndAreIndependentAndAimIsLocked() {
        bind();
        assertEquals(CastResult.ACCEPTED, engine.cast(actor, null, slash));
        var handle = engine.lastCast(actor);
        assertEquals(4, handle.windupTicks());
        assertEquals("strike", handle.animation());
        sim.face(actor, 0, 0, 1);
        sim.advance(3);
        assertEquals(-1, engine.status(handle).releasedAt());
        sim.advance(1);
        assertEquals(4, engine.status(handle).releasedAt());
        assertEquals(20, engine.cooldownRemaining(actor, "slash"));
        assertEquals(5, engine.recoveryRemaining(actor));
        assertFalse(engine.interruptCast(handle));
        sim.advance(1);
        assertTrue(sim.hits().isEmpty());
        sim.advance(1);
        assertEquals(93, sim.health(victim));
        assertEquals(6, sim.hits().getFirst().tick());
        assertTrue(active);
        assertEquals(1, engine.activeCasts());
        sim.advance(3);
        assertFalse(active);
        assertEquals(9, engine.status(handle).endedAt());
        assertEquals(0, engine.recoveryRemaining(actor));
        assertEquals(1, sim.hits().size());
        assertTrue(sim.errors().isEmpty());
    }

    @Test void missingResourcesRejectAndNoFallbackHitOrCooldown() {
        assertEquals(CastResult.MODEL_UNAVAILABLE, engine.cast(actor, null, slash));
        bind();
        sockets = false;
        assertEquals(CastResult.MODEL_UNAVAILABLE, engine.cast(actor, null, slash));
        assertFalse(active);
        sockets = true;
        hit = -1;
        assertEquals(CastResult.MODEL_UNAVAILABLE, engine.cast(actor, null, slash));
        hit = 6;
        assertEquals(CastResult.ACCEPTED, engine.cast(actor, null, slash));
        sim.advance(2);
        active = false;
        sim.advance(10);
        assertEquals(CastResult.MODEL_UNAVAILABLE, engine.status(engine.lastCast(actor)).result());
        assertEquals(0, engine.cooldownRemaining(actor, "slash"));
        assertEquals(0, engine.pendingTasks());
        assertTrue(sim.hits().isEmpty());
        assertEquals(4, sim.errors().size());
    }

    @Test void losingThePreparationSocketBeforeReleaseAbortsTheCast() {
        bind();
        assertEquals(CastResult.ACCEPTED, engine.cast(actor, null, slash));
        sockets = false;
        sim.advance(10);
        assertEquals(CastResult.MODEL_UNAVAILABLE, engine.status(engine.lastCast(actor)).result());
        assertEquals(0, engine.cooldownRemaining(actor, "slash"));
        assertFalse(active);
        assertTrue(sim.hits().isEmpty());
        assertEquals(1, sim.errors().size());
    }

    @Test void interruptOrReloadRemovesPendingHitAndPose() {
        bind();
        assertEquals(CastResult.ACCEPTED, engine.cast(actor, null, slash));
        sim.advance(3);
        assertTrue(engine.interruptCast(engine.lastCast(actor)));
        assertFalse(active);
        assertEquals(CastResult.ACCEPTED, engine.cast(actor, null, slash));
        sim.advance(5);
        engine.retireSkills(java.util.Set.of("slash"));
        assertFalse(active);
        sim.advance(10);
        assertTrue(sim.hits().isEmpty());
        assertEquals(0, engine.pendingTasks());
    }

    @Test void lostPermitAfterReleasePreventsMeleeDamage() {
        bind();
        var live = new AtomicBoolean(true);
        assertEquals(CastResult.ACCEPTED, engine.castChecked(actor, null, slash, 1, live::get));
        sim.advance(5);
        live.set(false);
        sim.advance(1);
        assertTrue(sim.hits().isEmpty());
        assertFalse(active);
    }

    @Test void sampleSocketOnReleaseAndDeduplicateOnlyWithinTheSameCast() {
        bind();
        hit = -1;
        var volley = compiler.compile("shot", """
                id: shot
                target: aim
                cast: {animation: strike}
                release:
                  - projectile: {speed: 40, range: 16, locator: hand, hitGroup: bolts, onHit: [{damage: 6}]}
                  - projectile: {speed: 40, range: 16, locator: hand, hitGroup: bolts, onHit: [{damage: 6}]}
                  - projectile: {speed: 40, range: 16, locator: hand, hitGroup: bolts, onHit: [{damage: 6}]}
                """);
        sim.setHitbox(victim, .6, 1.8);
        assertEquals(CastResult.ACCEPTED, engine.cast(actor, null, volley));
        sim.advance(4);
        assertEquals(3, engine.activeProjectiles());
        assertTrue(sim.hits().isEmpty());
        sim.advance(5);
        assertEquals(new Vec3(1,1,0), sim.projectileWorld().trails().getFirst().from());
        assertEquals(94, sim.health(victim));
        assertEquals(CastResult.ACCEPTED, engine.cast(actor, null, volley));
        sim.advance(9);
        assertEquals(88, sim.health(victim));
        assertEquals(CastResult.ACCEPTED, engine.cast(actor, null, volley));
        sim.projectileWorld().addObstacle(new Aabb(new Vec3(6,0,-1),new Vec3(6.3,3,1)));
        sim.advance(10);
        assertEquals(88, sim.health(victim));
        assertEquals(0, engine.activeProjectiles());
        assertTrue(sim.errors().isEmpty());
    }

    @Test void arcInterceptsWallAndDamagesBehindItExactlyOnce() {
        bind();
        hit = -1;
        var barrel = compiler.compile("barrel", """
                id: barrel
                target: point
                cast: {animation: strike, fx: {id: ring, at: point}}
                release:
                  - projectile:
                      locator: hand
                      flightFx: barrel_item
                      carry: true
                      impactBlocks: true
                      arcHeight: 1
                      speed: 20
                      range: 20
                      onHit:
                        - fx: {id: blast, at: point}
                        - area: {at: point, radius: 3.2, sight: false, effects: [{damage: 5}]}
                """);
        sim.projectileWorld().addObstacle(new Aabb(new Vec3(-1,-1,-5),new Vec3(20,0,5)));
        sim.face(actor,10,-1,0);
        var point = sim.pickGround(actor,16).orElseThrow();
        assertEquals(CastResult.ACCEPTED, engine.castAt(actor, point, barrel, 1));
        sim.projectileWorld().addObstacle(new Aabb(new Vec3(5,0,-1),new Vec3(6,5,1)));
        sim.advance(4);
        assertEquals(1, engine.activeProjectiles());
        assertEquals(100, sim.health(victim));
        sim.advance(16);
        var blasts = sim.pointEffects().stream().filter(f -> f.id().equals("blast")).toList();
        assertEquals(1, blasts.size());
        assertEquals(4.8, blasts.getFirst().point().position().x(), .001);
        assertTrue(blasts.getFirst().point().position().y() > 1);
        assertEquals(95, sim.health(victim));
        assertEquals(0, engine.activeProjectiles());
        assertTrue(sim.errors().isEmpty());
    }

    @Test void noAmbiguousTimelineAndNoImpactWithoutPosition() {
        assertThrows(IllegalArgumentException.class, () -> compiler.compile("a",
                "id: a\ncast: {animation: a, duration: 3t}\nrelease: [{damage: 5}]"));
        assertThrows(IllegalArgumentException.class, () -> compiler.compile("a",
                "id: a\ncast: {animation: a}\nrecovery: {duration: 4t}\nrelease: [{damage: 5}]"));
        assertThrows(IllegalArgumentException.class, () -> compiler.compile("a",
                "id: a\nrelease: [{projectile: {speed: 20, range: 20, impactBlocks: true, onHit: [{damage: 2}]}}]"));
    }
}
