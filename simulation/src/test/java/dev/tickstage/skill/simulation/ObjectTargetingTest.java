package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.core.object.ObjectSpec;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static dev.tickstage.skill.core.CastResult.ACCEPTED;
import static org.junit.jupiter.api.Assertions.*;

class ObjectTargetingTest {
    private final SkillSimulation sim = new SkillSimulation();
    private final SkillCompiler compiler = new SkillCompiler();
    private final UUID owner = sim.spawn("a", 100, 0, 0, 0);
    private final UUID ally = sim.spawn("a", 100, 0, 0, 2);
    private final UUID primary = sim.spawn("b", 100, 12, 0, 0);
    private final UUID near = sim.spawn("b", 100, 0, 0, 7);
    private final UUID far = sim.spawn("b", 100, 0, 0, -9);

    private void deploy(String initial, int count, int max, boolean retarget) {
        var skill = compiler.compile("spawn.yml", """
                id: volley
                target: self
                release:
                  - spawn:
                      group: sentry
                      count: %d
                      lifetime: 10s
                      initial: %s
                      maxTargets: %d
                      retarget: %s
                      verbs: {fire: seek, recall: return}
                      motion: {radius: 1, height: 0, spin: 0, speed: 1, range: 16, collision: 0.1, damage: 3, stagger: 0}
                """.formatted(count, initial, max, retarget));
        assertEquals(ACCEPTED, sim.engine().cast(owner, null, skill));
    }

    private void fire() {
        var command = compiler.compile("launch.yml", """
                id: fire
                target: {type: enemy, range: 16}
                release: [{command: {group: sentry, verb: fire}}]
                """);
        assertEquals(ACCEPTED, sim.engine().cast(owner, primary, command));
    }

    @AfterEach void close() {
        assertEquals(100, sim.health(ally));
        assertEquals(0, sim.engine().activeProjectiles());
        sim.close();
        assertTrue(sim.errors().isEmpty(), () -> sim.errors().toString());
    }

    @Test void primaryFirstThenNearestEnemiesInCreationOrderAcrossSmallSpawns() {
        deploy("orbit", 1, 3, false);
        deploy("orbit", 5, 3, false);
        fire();
        sim.advance(40);
        var targets = sim.hits().stream().map(SkillSimulation.Hit::request)
                .sorted(java.util.Comparator.comparingLong(dev.tickstage.skill.core.DamageRequest::objectId))
                .map(dev.tickstage.skill.core.DamageRequest::target).toList();
        assertEquals(List.of(primary, near, far, primary, near, far), targets);
        assertEquals(6, sim.hits().stream().map(h -> h.request().objectId()).distinct().count());
    }

    @Test void limitDoesNotDropPrimaryWhenOtherEnemiesAreCloser() {
        deploy("orbit", 4, 2, false);
        fire();
        sim.advance(30);
        assertEquals(94, sim.health(primary));
        assertEquals(94, sim.health(near));
        assertEquals(100, sim.health(far));
    }

    @Test void fewerEnemiesThanSlotsStillSharesAllShots() {
        sim.move(far, 20, 0, 0);
        deploy("orbit", 6, 8, false);
        fire();
        sim.advance(35);
        assertEquals(91, sim.health(primary));
        assertEquals(91, sim.health(near));
        assertEquals(100, sim.health(far));
    }

    @Test void guardSpreadsAcrossStaggeredScanTicks() {
        deploy("guard", 3, 3, false);
        sim.advance(19);
        assertEquals(97, sim.health(primary));
        assertEquals(97, sim.health(near));
        assertEquals(97, sim.health(far));
    }

    @Test void lostPrimaryRedirectsOnceKeepingFlightIdentity() {
        deploy("orbit", 1, 1, true);
        fire();
        sim.advance(3);
        sim.remove(primary);
        sim.advance(45);
        assertEquals(97, sim.health(near));
        assertEquals(100, sim.health(far));
        assertEquals(1, sim.hits().size());
        assertEquals(sim.objectEvents().getFirst().objectId(), sim.hits().getFirst().request().objectId());
    }

    @Test void secondLossReturnsWithoutStartingAnotherSearch() {
        deploy("orbit", 1, 1, true);
        fire();
        sim.advance(3);
        sim.move(primary, 20, 0, 0);
        sim.advance(1);
        sim.remove(near);
        sim.advance(30);
        assertTrue(sim.hits().isEmpty());
        assertEquals("orbit", sim.engine().objects(owner, "sentry").getFirst().state());
    }

    @Test void logicalObjectsCannotRequestLocking() {
        assertThrows(IllegalArgumentException.class,
                () -> new ObjectSpec("logical", 20, "idle", Map.of(), null, List.of(), 2, false));
        assertThrows(IllegalArgumentException.class,
                () -> new ObjectSpec("logical", 20, "idle", Map.of(), null, List.of(), 1, true));
    }
}
