package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.compiler.StatusCompiler;
import dev.tickstage.skill.core.*;
import dev.tickstage.skill.core.geometry.GroundPoint;
import dev.tickstage.skill.core.projectile.Aabb;
import dev.tickstage.skill.core.projectile.Vec3;
import dev.tickstage.skill.core.status.StatusDefinition;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static dev.tickstage.skill.core.CastResult.*;
import static org.junit.jupiter.api.Assertions.*;

class EclipseTest {
    private final SkillSimulation sim = new SkillSimulation();
    private final SkillEngine engine = sim.engine();
    private final UUID boss = sim.spawn("red", 100, 0, 2, 0);
    private final UUID player = sim.spawn("blue", 1000, 4, 1, 0);
    private final Map<String, Skill> skills = new HashMap<>();
    private final GroundPoint well;

    EclipseTest() throws IOException {
        var root = Path.of("../examples/eclipse");
        Map<String, StatusDefinition> statuses = new HashMap<>();
        try (var files = Files.list(root.resolve("statuses"))) {
            for (var f : files.toList()) {
                var status = new StatusCompiler().compile(f.toString(), Files.readString(f));
                statuses.put(status.id(), status);
            }
        }
        var compiler = new SkillCompiler(statuses);
        try (var files = Files.list(root.resolve("skills"))) {
            for (var f : files.toList()) {
                var skill = compiler.compile(f.toString(), Files.readString(f));
                skills.put(skill.id(), skill);
            }
        }
        sim.projectileWorld().addObstacle(new Aabb(new Vec3(-50,-1,-50), new Vec3(50,0,50)));
        sim.face(boss, 11, -2, 0);
        well = sim.pickGround(boss, 48).orElseThrow();
    }

    @AfterEach void close() {
        sim.close();
        assertTrue(sim.errors().isEmpty(), sim.errors()::toString);
    }

    private Skill skill(String name) { return skills.get("eclipse:" + name); }
    private int stacks(String id) { return engine.stacks(boss, player, "eclipse:" + id); }
    private void pulse(UUID owner) {
        assertEquals(ACCEPTED, engine.trigger(owner, owner, null, skill("miasma_pulse"), 1, () -> true, player::equals));
    }
    private void ticks(int count) {
        for (int i = 0; i < count; i += 2) {
            sim.advance(2);
            pulse(boss);
        }
    }

    @Test void fourWellsPauseResumeAndCleanseWithoutReplacingWindup() {
        for (var d : List.of(new Vec3(11,0,0), new Vec3(-11,0,0), new Vec3(0,0,11), new Vec3(0,0,-11)))
            assertEquals(ACCEPTED, engine.trigger(boss, null, new GroundPoint(well.world(), d, 0),
                    skill("moon_well"), 1, () -> true, player::equals));
        assertEquals(4, engine.activeZones());
        ticks(138);
        assertEquals(0, stacks("erosion"));
        sim.move(player, 11, 1, 0);
        ticks(10);
        assertEquals(138, stacks("exposure"));
        assertEquals(10, stacks("channel"));
        sim.move(player, 4, 1, 0);
        ticks(2);
        assertEquals(1, stacks("erosion"));
        assertEquals(0, stacks("channel"));
        ticks(12);
        assertEquals(ACCEPTED, engine.cast(boss, null, skill("totality")));
        var cast = engine.lastCast(boss);
        sim.move(player, -11, 1, 0);
        pulse(boss);
        ticks(8);
        assertEquals(1, stacks("erosion"));
        ticks(2);
        assertEquals(0, stacks("erosion"));
        assertEquals(0, stacks("exposure"));
        ticks(6);
        assertEquals(1, sim.effects().stream().filter(e -> e.id().equals("tickstage:chime")).count());
        assertSame(cast, engine.lastCast(boss));
        assertEquals(1, engine.activeCasts());
        assertTrue(engine.interruptCast(cast));
        assertFalse(sim.boundaries().isEmpty());
        engine.resetEncounter(boss);
        assertEquals(0, engine.activeZones());
        assertEquals(0, engine.activeStatuses());
    }

    @Test void isolatedSourcesAndLiveGuard() {
        var other = sim.spawn("red", 100, 0, 2, 1);
        var granted = new AtomicBoolean(true);
        assertEquals(ACCEPTED, engine.trigger(boss, null, well, skill("moon_well"), 1, () -> true, id -> granted.get()));
        sim.move(player, 11, 1, 0);
        for (int i = 0; i < 70; i++) { pulse(boss); pulse(other); sim.advance(2); }
        assertEquals(0, stacks("erosion"));
        assertEquals(1, engine.stacks(other, player, "eclipse:erosion"));
        granted.set(false);
        ticks(140);
        assertEquals(1, stacks("erosion"));
        engine.resetEncounter(boss);
        assertEquals(0, stacks("erosion"));
        assertEquals(1, engine.stacks(other, player, "eclipse:erosion"));
        engine.clearSkills(skills.keySet());
        assertEquals(0, engine.activeStatuses());
    }

    @Test void persistentZoneRechecksEligibilityOnEntryPulseExitAndRetirement() {
        var zone = new SkillCompiler().compile("field", """
                id: sample:field
                target: point
                release:
                  - zone:
                      at: point
                      target: mob_players
                      shape: cylinder
                      radius: 2
                      height: 5
                      duration: 40t
                      interval: 2t
                      onEnter: [{damage: 1}]
                      onPulse: [{damage: 2}]
                      onExit: [{damage: 3}]
                """);
        var permit = new AtomicBoolean(true);
        assertEquals(ACCEPTED, engine.trigger(boss, null, well, zone, 1, () -> true, id -> permit.get()));
        sim.move(player, 11, 1, 0);
        sim.advance(2);
        assertEquals(997, sim.health(player));
        sim.advance(2);
        assertEquals(995, sim.health(player));
        permit.set(false);
        sim.advance(2);
        assertEquals(995, sim.health(player));
        permit.set(true);
        sim.advance(2);
        assertEquals(992, sim.health(player));
        sim.move(player, 5, 1, 0);
        sim.advance(2);
        assertEquals(989, sim.health(player));
        assertEquals(1, engine.retireSkills(Set.of(zone.id())));
        sim.move(player, 11, 1, 0);
        sim.advance(40);
        assertEquals(989, sim.health(player));
        assertEquals(0, engine.activeZones());
    }

    @Test void allSevenStrikesScaleOnceAndIgnoreOtherCasters() {
        ticks(560);
        assertEquals(3, stacks("erosion"));
        for (var entry : Map.of("afterglow",10, "brand",10, "comet",7, "lance",11,
                "scythe",11, "totality",24, "undertow",14).entrySet()) {
            var skill = skill(entry.getKey());
            sim.face(boss, 4, skill.pointTarget() ? -2 : 0, 0);
            assertEquals(INVALID_TARGET, engine.trigger(boss, null, null, skill, 1, () -> true, player::equals));
            assertEquals(ACCEPTED, engine.cast(boss, null, skill));
            sim.advance(skill.windupTicks());
            assertEquals(skill.id(), sim.hits().getLast().request().skillId());
            assertEquals(entry.getValue() * 2.5, sim.hits().getLast().request().amount());
            pulse(boss);
            sim.advance(10);
        }
        assertEquals(7, sim.hits().size());
    }
}
