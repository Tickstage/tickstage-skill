package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.core.Skill;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static dev.tickstage.skill.core.CastResult.ACCEPTED;
import static org.junit.jupiter.api.Assertions.*;

class BladePoseTest {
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
                  motion: {radius: 2.4, height: 1.6, spin: 6, speed: 0.88, range: 32, collision: 0.08,
                    damage: 4, stagger: 2, aimTicks: 6, acceleration: 0.14, turn: 24, tip: 0.62,
                    formation: {columns: 6, spacing: 1.28, rowHeight: 1.25, height: 1.15, forward: 1, arc: 1, duration: 13}}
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

    @Test void holdsSlotsWhileAimingAndSweepsEachTipToFirstContact() {
        sim.face(owner, 1, 0, 0);
        sim.setHitbox(target, .6, 1.8);
        command("line");
        sim.advance(16);
        var slots = sim.engine().movingObjects(12);
        assertEquals(12, slots.size());
        assertEquals(2, slots.stream().map(p -> p.position().y()).distinct().count());
        assertTrue(slots.stream().allMatch(p -> p.state().equals("formation")));
        command("attack");
        sim.advance(6);
        var before = sim.engine().movingObjects(12);
        for (int i = 0; i < 12; i++) {
            var p = before.get(i);
            assertEquals("aim", p.state());
            assertEquals(.62, p.tip());
            assertEquals(slots.get(i).position(), p.position());
            assertTrue(p.forward().dot(sim.position(target).subtract(p.position()).normalize()) > .999);
        }
        var struck = new java.util.HashSet<Long>();
        for (int tick = 0; tick < 50; tick++) {
            sim.advance(1);
            var after = sim.engine().movingObjects(12);
            if (tick == 0) {
                assertEquals("seek", after.getFirst().state());
                assertEquals(.14, after.get(0).position().subtract(before.get(0).position()).length(), 1e-8);
                assertEquals(before.subList(1, 12), after.subList(1, 12));
            }
            for (var hit : sim.hits()) {
                long id = hit.request().objectId();
                if (!struck.add(id)) continue;
                var p = after.stream().filter(v -> v.id() == id).findFirst().orElseThrow();
                var old = before.stream().filter(v -> v.id() == id).findFirst().orElseThrow();
                assertEquals("return", p.state());
                assertEquals(11.62, p.position().x(), 1e-6);
                assertEquals(1, p.forward().dot(p.position().subtract(old.position()).normalize()), 1e-8);
            }
            before = after;
        }
        assertEquals(12, struck.size());
        assertEquals(12, sim.hits().size());
    }
}
