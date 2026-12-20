package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.core.CombatLimits;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.object.ObjectEvent.Kind;
import dev.tickstage.skill.core.projectile.Aabb;
import dev.tickstage.skill.core.projectile.Vec3;
import dev.tickstage.skill.core.resource.ResourceDefinition;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static dev.tickstage.skill.core.CastResult.*;
import static org.junit.jupiter.api.Assertions.*;

class FlightTerrainTest {
    private final SkillCompiler compiler = new SkillCompiler();
    private final Skill summon = compiler.compile("summon.yml", """
            id: summon
            target: self
            cost: {mana: 2}
            release:
              - spawn:
                  group: swords
                  count: 12
                  lifetime: 10s
                  initial: orbit
                  verbs: {attack: seek, recall: return, line: formation}
                  motion: {radius: 2.4, height: 1.6, spin: 6, speed: 0.8, range: 32, collision: 0.22, damage: 4, stagger: 2}
            """);
    private final Skill attack = compiler.compile("attack.yml", """
            id: attack
            target: {type: enemy, range: 32}
            release: [{command: {group: swords, verb: attack}}]
            """);
    private final Skill line = compiler.compile("line.yml", """
            id: line
            target: self
            release: [{command: {group: swords, verb: line}}]
            """);
    private static final Map<String, ResourceDefinition> POOL = Map.of("mana", new ResourceDefinition(20, 20, 0));

    @Test void clippedRingDoesNotLoseSwordsWhenFiringAwayFromWall() {
        try (var sim = new SkillSimulation(POOL)) {
            var owner = sim.spawn("a", 100, 0, 0, 0);
            var enemy = sim.spawn("b", 100, -10, 0, 0);
            sim.projectileWorld().addObstacle(new Aabb(new Vec3(1.5, -4, -8), new Vec3(3.5, 4, 8)));
            var engine = sim.engine();
            assertEquals(ACCEPTED, engine.cast(owner, null, summon));
            for (int i = 0; i < 100; i++) {
                if (i == 10) assertEquals(ACCEPTED, engine.cast(owner, enemy, attack));
                for (var sword : engine.objects(owner, "swords")) assertTrue(sword.position().x() < 1.5 - .22);
                sim.advance(1);
            }
            assertEquals(12, engine.activeObjects());
            assertTrue(engine.objects(owner, "swords").stream().allMatch(s -> s.state().equals("orbit")));
            assertEquals(0, sim.objectEvents().stream().filter(e -> e.kind() == Kind.DISSOLVED).count());
            assertEquals(12, sim.hits().size());
            assertTrue(sim.errors().isEmpty());
        }
    }

    @Test void thinWallCannotBeSkippedBySpawnOrManualFormationDuringPursuit() {
        try (var sim = new SkillSimulation(POOL)) {
            var owner = sim.spawn("a", 100, 0, 0, 0);
            sim.face(owner, 0, 0, 1);
            var enemy = sim.spawn("b", 100, 10, 0, 0);
            sim.projectileWorld().addObstacle(new Aabb(new Vec3(1, .01, -10), new Vec3(1.05, 5, 10)));
            assertEquals(ACCEPTED, sim.engine().cast(owner, null, summon));
            for (int tick = 0; tick < 90; tick++) {
                if (tick == 1 || tick == 30) assertEquals(ACCEPTED, sim.engine().cast(owner, enemy, attack));
                if (tick == 4) assertEquals(ACCEPTED, sim.engine().cast(owner, null, line));
                for (var sword : sim.engine().objects(owner, "swords"))
                    assertTrue(sword.position().x() < 1 - .22, sword::toString);
                sim.advance(1);
            }
            assertTrue(sim.hits().isEmpty());
            assertEquals(12, sim.engine().activeObjects());
            assertTrue(sim.errors().isEmpty());
        }
    }

    @Test void terrainPlacedOverAnExistingObjectNeverLetsItAttackThroughTheWall() {
        try (var sim = new SkillSimulation(POOL)) {
            var owner = sim.spawn("a", 100, 0, 0, 0);
            var enemy = sim.spawn("b", 100, 10, 0, 0);
            var engine = sim.engine();
            assertEquals(ACCEPTED, engine.cast(owner, null, summon));
            sim.projectileWorld().addObstacle(new Aabb(new Vec3(1.5, .01, -5), new Vec3(3.5, 4, 5)));
            assertEquals(ACCEPTED, engine.cast(owner, enemy, attack));
            sim.advance(80);
            assertTrue(sim.hits().isEmpty());
            assertEquals(12, engine.activeObjects());
            assertTrue(engine.objects(owner, "swords").stream().allMatch(s -> s.state().equals("orbit")));
            assertTrue(sim.errors().isEmpty());
        }
    }

    @Test void formationTracksHorizontalFacingEvenWhenAimingUpward() {
        try (var sim = new SkillSimulation(POOL)) {
            var owner = sim.spawn("a", 100, 0, 0, 0);
            assertEquals(ACCEPTED, sim.engine().cast(owner, null, summon));
            assertEquals(ACCEPTED, sim.engine().cast(owner, null, line));
            sim.face(owner, 1, 2, 0);
            sim.advance(10);
            var first = sim.engine().objects(owner, "swords").getFirst().position();
            assertEquals(0, first.x(), 1e-8);
            assertEquals(-2.4, first.z(), 1e-8);
            sim.face(owner, 0, 0, -1);
            sim.advance(10);
            first = sim.engine().objects(owner, "swords").getFirst().position();
            assertEquals(-2.4, first.x(), 1e-8);
            assertEquals(0, first.z(), 1e-8);
        }
    }

    @Test void movementBudgetRejectsBeforeChargingAndRecoversOnDetach() {
        try (var sim = new SkillSimulation(POOL, new CombatLimits(10, 10, 10, 64, 32, 64, 12))) {
            var a = sim.spawn("a", 100, 0, 0, 0);
            var b = sim.spawn("a", 100, 0, 0, 0);
            var engine = sim.engine();
            assertEquals(ACCEPTED, engine.cast(a, null, summon));
            assertEquals(CAPACITY, engine.cast(b, null, summon));
            assertEquals(20, engine.balance(b, "mana"));
            assertEquals(12, engine.activeObjects());
            engine.detach(a);
            assertEquals(ACCEPTED, engine.cast(b, null, summon));
            assertEquals(18, engine.balance(b, "mana"));
        }
    }
}
