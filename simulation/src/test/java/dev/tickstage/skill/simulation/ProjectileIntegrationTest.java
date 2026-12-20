package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.core.CastResult;
import dev.tickstage.skill.core.projectile.Aabb;
import dev.tickstage.skill.core.projectile.Vec3;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ProjectileIntegrationTest {
    private final SkillSimulation sim = new SkillSimulation();
    private final java.util.UUID player = sim.spawn("blue", 100, 0, 0, 0);
    private final java.util.UUID target = sim.spawn("red", 100, 12, 0, 0);

    @Test void revokedRecipientIsSkippedEvenAfterTheCastEnds() {
        var shot = new SkillCompiler().compile("shot", """
                id: shot
                release:
                  - projectile: {speed: 20, range: 16, onHit: [{damage: 4}]}
                """);
        var permitted = new java.util.concurrent.atomic.AtomicBoolean(true);
        assertEquals(CastResult.ACCEPTED, sim.engine().castChecked(player, target, shot, 1, () -> true, id -> permitted.get()));
        assertEquals(0, sim.engine().activeCasts());
        sim.advance(3);
        permitted.set(false);
        sim.advance(16);
        assertEquals(0, sim.engine().activeProjectiles());
        assertTrue(sim.hits().isEmpty());
        assertEquals(CastResult.INVALID_TARGET, sim.engine().castChecked(player, target, shot, 1, () -> true, id -> false));
    }

    @Test void launchedProjectileSurvivesCastAndStopsAtWallAfterHittingBystander() {
        var skill = new SkillCompiler().compile("lance", """
                id: lance
                release:
                  - projectile:
                      speed: 240
                      range: 16
                      pierce: 2
                      onHit: [{damage: 5}]
                """);
        var ally = sim.spawn("blue", 100, 1, 0, 0);
        var closer = sim.spawn("red", 100, 3, 0, 0);
        assertEquals(CastResult.ACCEPTED, sim.engine().cast(player, target, skill));
        sim.projectileWorld().addObstacle(new Aabb(new Vec3(5,-1,-1), new Vec3(6,1,1)));
        assertEquals(0, sim.engine().activeCasts());
        assertEquals(1, sim.engine().activeProjectiles());
        sim.advance(1);
        assertEquals(95, sim.health(closer));
        assertEquals(100, sim.health(ally));
        assertEquals(100, sim.health(target));
        assertEquals(0, sim.engine().activeProjectiles());
        assertTrue(sim.errors().isEmpty());
    }

    @Test void interruptStopsBurstButOnlyDetachCleansUpLaunchedShots() {
        var skill = new SkillCompiler().compile("burst", """
                id: burst
                release:
                  - repeat:
                      count: 3
                      interval: 2t
                      effects:
                        - projectile: {speed: 20, range: 16, onHit: [{damage: 4}]}
                """);
        sim.engine().cast(player, target, skill);
        sim.advance(2);
        assertTrue(sim.engine().interrupt(player));
        sim.advance(10);
        assertEquals(1, sim.hits().size());
        assertEquals(1, sim.engine().activeProjectiles());
        sim.engine().detach(player);
        sim.advance(20);
        assertEquals(1, sim.hits().size());
        assertEquals(0, sim.engine().activeProjectiles());
    }
}
