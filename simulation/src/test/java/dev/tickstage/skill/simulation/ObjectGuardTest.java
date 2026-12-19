package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.core.object.ObjectEvent.Kind;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static dev.tickstage.skill.core.CastResult.ACCEPTED;
import static dev.tickstage.skill.core.CastResult.NO_OBJECT;
import static org.junit.jupiter.api.Assertions.*;

class ObjectGuardTest {
    private final SkillSimulation sim = new SkillSimulation();
    private final SkillCompiler compiler = new SkillCompiler();
    private final UUID owner = sim.spawn("a", 100, 0, 0, 0);
    private final UUID ally = sim.spawn("a", 100, 2, 0, 0);
    private final UUID near = sim.spawn("b", 100, 5, 0, 0);
    private final UUID far = sim.spawn("b", 100, -8, 0, 0);

    private void deploy(String initial, int count) {
        var skill = compiler.compile("guard.yml", """
                id: turret
                target: self
                release:
                  - spawn:
                      group: sentry
                      count: %d
                      lifetime: 10s
                      initial: %s
                      verbs: {arm: guard, recall: return, fire: seek}
                      motion: {radius: 1, height: 0, spin: 0, speed: 1, range: 10, collision: 0.1, damage: 3, stagger: 2}
                """.formatted(count, initial));
        assertEquals(ACCEPTED, sim.engine().cast(owner, null, skill));
    }

    private dev.tickstage.skill.core.CastResult order(String verb, UUID enemy) {
        String yaml = "id: " + verb + "\ntarget: " + (enemy == null ? "self" : "{type: enemy, range: 10}")
                + "\nrelease: [{command: {group: sentry, verb: " + verb + "}}]";
        return sim.engine().cast(owner, enemy, compiler.compile(verb + ".yml", yaml));
    }

    private String mode() {
        return sim.engine().objects(owner, "sentry").getFirst().state();
    }

    @AfterEach void close() {
        assertEquals(0, sim.engine().activeProjectiles());
        assertEquals(100, sim.health(ally));
        sim.close();
        assertTrue(sim.errors().isEmpty(), () -> sim.errors().toString());
    }

    @Test void continuousGuardUsesTheNearestHostileAndSameInstanceOncePerCycle() {
        deploy("guard", 1);
        sim.advance(40);
        assertEquals(List.of(5L, 25L), sim.hits().stream().map(SkillSimulation.Hit::tick).toList());
        assertEquals(94, sim.health(near));
        assertEquals(100, sim.health(far));
        assertEquals("guard", mode());
        assertEquals(1, sim.objectEvents().stream().map(e -> e.objectId()).distinct().count());
        assertEquals(2, sim.objectEvents().stream().filter(e -> e.kind() == Kind.HIT).count());
        assertEquals(2, sim.objectEvents().stream().filter(e -> e.kind() == Kind.ARRIVED).count());
    }

    @Test void acquiringIsStaggeredByInstanceAndManualArmingIsSupported() {
        deploy("orbit", 3);
        sim.advance(20);
        assertTrue(sim.hits().isEmpty());
        assertEquals(ACCEPTED, order("arm", null));
        sim.advance(3);
        assertEquals(List.of(21L, 22L, 23L), sim.objectEvents().stream()
                .filter(e -> e.kind() == Kind.STATE_CHANGED && e.state().equals("seek")).map(e -> e.tick()).toList());
        assertEquals(ACCEPTED, order("recall", null));
        sim.advance(60);
        assertTrue(sim.hits().isEmpty());
        assertTrue(sim.engine().objects(owner, "sentry").stream().allMatch(s -> s.state().equals("orbit")));
    }

    @Test void recallDuringAutomaticReturnDisarmsEvenIfTheFlightAlreadySaysReturn() {
        deploy("guard", 1);
        sim.advance(5);
        assertEquals("return", mode());
        assertEquals(ACCEPTED, order("recall", null));
        assertEquals(NO_OBJECT, order("recall", null));
        sim.advance(80);
        assertEquals("orbit", mode());
        assertEquals(1, sim.hits().size());
    }

    @Test void lostTargetDoesNotDisableTheNextAutomaticAcquisition() {
        deploy("guard", 1);
        sim.advance(2);
        sim.remove(near);
        sim.advance(16);
        assertEquals("guard", mode());
        assertTrue(sim.hits().isEmpty());
        sim.advance(22);
        assertEquals(97, sim.health(far));
        assertEquals("guard", mode());
    }

    @Test void explicitTargetOverridesAutomaticPursuitAndStopsAfterOneHit() {
        deploy("guard", 1);
        sim.advance(2);
        assertEquals("seek", mode());
        assertEquals(ACCEPTED, order("fire", far));
        sim.advance(80);
        assertEquals(97, sim.health(far));
        assertEquals(100, sim.health(near));
        assertEquals("orbit", mode());
        assertEquals(1, sim.hits().size());
    }

    @Test void outOfRangeEnemiesNeverTriggerAnAttack() {
        deploy("guard", 1);
        sim.move(near, 11, 0, 0);
        sim.move(far, -12, 0, 0);
        sim.advance(100);
        assertEquals("guard", mode());
        assertEquals(1, sim.objectEvents().size());
        assertTrue(sim.hits().isEmpty());
    }
}
