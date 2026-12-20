package dev.tickstage.skill.simulation;

import dev.tickstage.skill.core.geometry.AreaTarget;
import dev.tickstage.skill.core.geometry.AreaQuery;
import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.core.*;
import dev.tickstage.skill.core.projectile.Aabb;
import dev.tickstage.skill.core.projectile.Vec3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static dev.tickstage.skill.core.CastResult.*;
import static org.junit.jupiter.api.Assertions.*;

class WardenTest {
    private final SkillSimulation sim = new SkillSimulation();
    private final SkillEngine engine = sim.engine();
    private final java.util.UUID boss = sim.spawn("red", 100, 0, 2, 0);

    private Skill load(String name) throws IOException {
        var path = Path.of("../examples/warden/skills", name + ".yml");
        var skill = new SkillCompiler().compile(name, Files.readString(path));
        assertEquals("warden:" + name, skill.id());
        assertEquals(16, skill.range());
        assertEquals(1, skill.maxLevel());
        return skill;
    }

    @AfterEach void close() {
        sim.close();
        assertTrue(sim.errors().isEmpty());
    }

    @Test void obstructedEnemyCannotConsumeTheNearestVisibleSlot() {
        var hidden = sim.spawn("blue", 100, 4, 2, 0);
        var visible = sim.spawn("blue", 100, 0, 2, 6);
        sim.projectileWorld().addObstacle(new Aabb(new Vec3(1,0,-1), new Vec3(2,5,1)));
        assertFalse(sim.canTarget(boss, boss, hidden, 8));
        assertEquals(visible, sim.nearestEnemy(boss, boss, 8, Set.of()).orElseThrow());
        sim.projectileWorld().clearObstacles();
        assertTrue(sim.canTarget(boss, boss, hidden, 8));
        assertEquals(hidden, sim.nearestEnemy(boss, boss, 8, Set.of()).orElseThrow());
    }

    @Test void onlyPermittedPlayersConsumeSlots() {
        var near = sim.spawn("blue", 20, 1, 2, 0);
        var denied = sim.spawn("blue", 20, 2, 2, 0);
        var far = sim.spawn("blue", 20, 3, 2, 0);
        sim.setRole(boss, SkillSimulation.Role.MONSTER);
        sim.setRole(near, SkillSimulation.Role.MONSTER);
        sim.setRole(denied, SkillSimulation.Role.PLAYER);
        sim.setRole(far, SkillSimulation.Role.PLAYER);
        var shape = new dev.tickstage.skill.core.geometry.AreaShape.Sphere(5);
        var aim = new dev.tickstage.skill.core.projectile.Aim(sim.position(boss), new Vec3(1,0,0));
        assertEquals(java.util.List.of(far), sim.areas().select(new AreaQuery.Search(boss, boss, boss, aim, null, shape, 1, false, AreaTarget.MOB_PLAYERS, AreaQuery.Sort.NEAREST, id -> !id.equals(denied))));
        sim.setRole(boss, SkillSimulation.Role.PLAYER);
        assertTrue(sim.areas().select(new AreaQuery.Search(boss, boss, boss, aim, null, shape, 1, false, AreaTarget.MOB_PLAYERS, AreaQuery.Sort.NEAREST, id -> true)).isEmpty());
    }

    @Test void pointSamplesVictimsAtRelease() throws IOException {
        var slam = load("quake_slam");
        sim.projectileWorld().addObstacle(new Aabb(new Vec3(-30, -1, -30), new Vec3(30, 0, 30)));
        sim.face(boss, 6, -2, 0);
        var point = sim.pickGround(boss, 16).orElseThrow();
        var runner = sim.spawn("blue", 100, 6, 1, 0);
        var edge = sim.spawn("blue", 100, 6, 1, 4);
        assertEquals(ACCEPTED, engine.castAtChecked(boss, point, slam, 1, () -> true));
        sim.advance(23);
        assertEquals(100, sim.health(edge));
        sim.move(runner, 6, 1, 4.01);
        sim.advance(1);
        assertEquals(94, sim.health(edge));
        assertEquals(100, sim.health(runner));
        assertEquals(8, sim.warnings().size());
        assertTrue(sim.warnings().stream().allMatch(w -> point.equals(w.point()) && w.tick() < 24));
    }

    @Test void turnAndMovementCannotRedirectTheAnnouncedSector() throws IOException {
        var cone = load("sunder_cone");
        sim.face(boss, 1, 0, 0);
        var front = sim.spawn("blue", 100, 7, 1, 0);
        var edge = sim.spawn("blue", 100, 4, 1, 4);
        var side = sim.spawn("blue", 100, 4, 1, 4.01);
        var behind = sim.spawn("blue", 100, 2, 1, 0);
        assertEquals(ACCEPTED, engine.castChecked(boss, null, cone, 1, () -> true));
        sim.face(boss, -1, 0, 0);
        sim.move(boss, -1, 2, 0);
        sim.move(behind, -2, 1, 0);
        sim.advance(29);
        assertEquals(100, sim.health(front));
        sim.advance(1);
        assertEquals(92, sim.health(front));
        assertEquals(92, sim.health(edge));
        assertEquals(100, sim.health(side));
        assertEquals(100, sim.health(behind));
        assertEquals(10, sim.warnings().size());
        var first = sim.warnings().getFirst();
        assertTrue(sim.warnings().stream().allMatch(w -> first.aim().equals(w.aim()) && first.shape() == w.shape()));
    }

    @Test void interruptRevokeAndRetireStopDamageAndWarnings() throws IOException {
        var cone = load("sunder_cone");
        sim.face(boss, 1, 0, 0);
        var victim = sim.spawn("blue", 100, 3, 1, 0);
        var permit = new AtomicBoolean(true);
        assertEquals(ACCEPTED, engine.castChecked(boss, null, cone, 1, permit::get));
        assertTrue(engine.interrupt(boss));
        sim.advance(31);
        assertEquals(1, sim.warnings().size());
        assertEquals(ACCEPTED, engine.castChecked(boss, null, cone, 1, permit::get));
        var handle = engine.lastCast(boss);
        permit.set(false);
        sim.advance(3);
        assertEquals(2, sim.warnings().size());
        assertEquals(NOT_AUTHORIZED, engine.status(handle).result());
        assertEquals(ACCEPTED, engine.cast(boss, null, cone));
        var count = sim.warnings().size();
        assertEquals(0, engine.clearSkills(Set.of("other:wave")));
        assertEquals(1, engine.clearSkills(Set.of(cone.id())));
        sim.advance(35);
        assertEquals(count, sim.warnings().size());
        assertEquals(100, sim.health(victim));
    }
}
