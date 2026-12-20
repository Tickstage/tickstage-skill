package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.object.ObjectEvent.Kind;
import dev.tickstage.skill.core.object.ObjectSnapshot;
import dev.tickstage.skill.core.projectile.Aabb;
import dev.tickstage.skill.core.projectile.Vec3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static dev.tickstage.skill.core.CastResult.ACCEPTED;
import static org.junit.jupiter.api.Assertions.*;

class ObjectFlightTest {
    private final SkillSimulation sim = new SkillSimulation();
    private final UUID owner = sim.spawn("blue", 100, 0, 0, 0);
    private final UUID target = sim.spawn("red", 100, 12, 0, 0);
    private final SkillCompiler compiler = new SkillCompiler();
    private final Skill summon = compiler.compile("summon.yml", """
            id: summon
            target: self
            release:
              - spawn:
                  group: swords
                  count: 12
                  lifetime: 10s
                  initial: orbit
                  verbs: {attack: seek, recall: return, line: formation}
                  motion: {radius: 2.4, height: 1.6, spin: 6, speed: 0.8, range: 32, collision: 0.22, damage: 4, stagger: 2}
            """);

    @BeforeEach void spawn() {
        assertEquals(ACCEPTED, sim.engine().cast(owner, null, summon));
        assertEquals(0, sim.engine().activeCasts());
        assertEquals(12, sim.engine().activeObjects());
    }

    @AfterEach void close() {
        sim.close();
        assertTrue(sim.errors().isEmpty(), () -> sim.errors().toString());
    }

    private void command(String verb) {
        boolean attack = verb.equals("attack");
        String yaml = "id: " + verb + "\ntarget: " + (attack ? "{type: enemy, range: 32}" : "self")
                + "\nrelease: [{command: {group: swords, verb: " + verb + "}}]";
        assertEquals(ACCEPTED, sim.engine().cast(owner, attack ? target : null, compiler.compile(verb + ".yml", yaml)));
    }

    private long events(Kind kind) {
        return sim.objectEvents().stream().filter(e -> e.kind() == kind).count();
    }

    private void assertBackInOrbit() {
        assertEquals(12, events(Kind.ARRIVED));
        var objects = sim.engine().objects(owner, "swords");
        assertEquals(12, objects.size());
        for (ObjectSnapshot sword : objects) {
            assertEquals("orbit", sword.state());
            Vec3 delta = sword.position().subtract(sim.position(owner));
            assertEquals(2.4, Math.hypot(delta.x(), delta.z()), 1e-8);
            assertEquals(1.6, delta.y(), 1e-8);
        }
    }

    @Test void staggeredFlightHitsOncePerSwordThenReturnsToMovingOwner() {
        command("attack");
        sim.advance(5);
        sim.move(target, 12, 0, 2);
        sim.advance(20);
        sim.move(owner, 0, 0, 1);
        sim.advance(60);
        assertEquals(12, events(Kind.HIT));
        assertEquals(12, sim.hits().size());
        assertEquals(52, sim.health(target), 1e-8);
        assertTrue(sim.hits().getFirst().tick() < sim.hits().getLast().tick());
        assertBackInOrbit();
    }

    @Test void recallStopsAlreadyLaunchedAndStillWaitingSwords() {
        command("attack");
        sim.advance(6);
        assertTrue(sim.engine().objects(owner, "swords").stream().anyMatch(s -> s.position().x() > 4));
        command("recall");
        sim.advance(50);
        assertEquals(100, sim.health(target));
        assertEquals(0, events(Kind.HIT));
        assertBackInOrbit();
    }

    @Test void solidWallBlocksEveryOutgoingSword() {
        command("attack");
        sim.projectileWorld().addObstacle(new Aabb(new Vec3(6, .01, -6), new Vec3(7, 5, 6)));
        sim.advance(80);
        assertEquals(12, events(Kind.BLOCKED));
        for (var event : sim.objectEvents()) {
            if (event.kind() == Kind.BLOCKED) assertEquals(6 - .22, event.position().x(), 1e-8);
            if (event.kind() == Kind.ARRIVED) assertEquals(1.6, event.position().y(), 1e-8);
        }
        assertTrue(sim.hits().isEmpty());
        assertBackInOrbit();
    }

    @Test void losingTheTargetReturnsTheGroupAndRemovingTheOwnerCleansItUp() {
        command("attack");
        sim.advance(4);
        sim.remove(target);
        sim.advance(60);
        assertTrue(sim.hits().isEmpty());
        assertBackInOrbit();
        sim.remove(owner);
        assertEquals(0, sim.engine().activeObjects());
        sim.advance(220);
        assertEquals(12, events(Kind.DISSOLVED));
        assertEquals(0, events(Kind.EXPIRED));
    }

    @Test void formationUsesEverySlotAndFollowsTheCaster() {
        sim.face(owner, 0, 0, 1);
        command("line");
        sim.advance(12);
        sim.move(owner, 1, 2, 3);
        sim.advance(10);
        var line = sim.engine().objects(owner, "swords");
        assertEquals(12, line.size());
        for (int i = 0; i < line.size(); i++) {
            var sword = line.get(i);
            assertEquals("formation", sword.state());
            assertEquals(1 + 2.4 - i * 4.8 / 11, sword.position().x(), 1e-8);
            assertEquals(3.6, sword.position().y(), 1e-8);
            assertEquals(3, sword.position().z(), 1e-8);
        }
        command("recall");
        sim.advance(25);
        assertBackInOrbit();
    }
}
