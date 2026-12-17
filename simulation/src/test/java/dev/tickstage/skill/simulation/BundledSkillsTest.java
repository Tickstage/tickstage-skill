package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.ResourceCompiler;
import dev.tickstage.skill.compiler.ComboCompiler;
import dev.tickstage.skill.core.combo.ComboEngine;
import java.util.function.Predicate;
import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.compiler.StatusCompiler;
import dev.tickstage.skill.core.CastResult;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.projectile.Aabb;
import dev.tickstage.skill.core.projectile.Vec3;
import dev.tickstage.skill.core.status.StatusDefinition;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class BundledSkillsTest {
    private static Path resource(String name) throws Exception {
        return Path.of(BundledSkillsTest.class.getResource("/" + name).toURI());
    }

    static Stream<Skill> skills() throws Exception {
        var statuses = new HashMap<String, StatusDefinition>();
        try (var paths = Files.list(resource("statuses"))) {
            for (var file : paths.toList()) {
                var status = new StatusCompiler().compile(file.toString(), Files.readString(file));
                assertNull(statuses.put(status.id(), status));
            }
        }
        var compiler = new SkillCompiler(statuses).withLibrary(resource("fragments"), null);
        var skills = new HashMap<String, Skill>();
        try (var paths = Files.list(resource("skills"))) {
            for (var file : paths.toList()) {
                var skill = compiler.compile(file.toString(), Files.readString(file));
                assertNull(skills.put(skill.id(), skill));
            }
        }
        return skills.values().stream();
    }

    @ParameterizedTest(name = "sample {index}")
    @MethodSource("skills")
    void runsToCompletionWithoutGameClasses(Skill skill) throws Exception {
        var resources = new ResourceCompiler().compile("resources.yml", Files.readString(resource("resources.yml")));
        try (var sim = new SkillSimulation(resources)) {
            var actor = sim.spawn("blue", 100, 0, 0, 0);
            var target = sim.spawn(skill.allyTarget() ? "blue" : "red", 1000, 4, 0, 0);
            sim.setAttribute(actor, "attack", 4);
            if (skill.pointTarget()) {
                sim.projectileWorld().addObstacle(new Aabb(new Vec3(-10, -2, -10), new Vec3(10, -1, 10)));
                sim.face(actor, 4, -1, 0);
            }
            if (skill.id().equals("frost_break")) {
                assertEquals(CastResult.NO_ZONE, sim.engine().cast(actor, null, skill));
                var seal = skills().filter(s -> s.id().equals("frost_seal")).findFirst().orElseThrow();
                assertEquals(CastResult.ACCEPTED, sim.engine().cast(actor, null, seal));
            }
            assertEquals(CastResult.ACCEPTED, sim.engine().cast(actor, skill.selfTarget() || skill.needsNoEntity() ? null : target, skill));
            sim.advance(300);
            assertTrue(sim.errors().isEmpty(), () -> skill.id() + ": " + sim.errors());
            assertEquals(0, sim.engine().activeMotions());
            assertEquals(0, sim.engine().activeStatuses());
            assertEquals(0, sim.engine().activeCasts());
            assertEquals(0, sim.engine().activeProjectiles());
            assertEquals(0, sim.engine().activeZones());
            assertEquals(0, sim.engine().pendingTasks());
        }
    }

    @Test void frostCirclePreviewsTheLockedGroundThenRootsEntrantsAndPulsesThreeTimes() throws Exception {
        var field = skills().filter(s -> s.id().equals("frost_circle")).findFirst().orElseThrow();
        var resources = new ResourceCompiler().compile("resources.yml", Files.readString(resource("resources.yml")));
        try (var sim = new SkillSimulation(resources)) {
            var player = sim.spawn("blue", 20, 0, 2, 0);
            var target = sim.spawn("red", 40, 6, 1, 0);
            var ally = sim.spawn("blue", 20, 6, 1, 1);
            var outside = sim.spawn("red", 40, 10, 1, 0);
            sim.projectileWorld().addObstacle(new Aabb(new Vec3(-10, -1, -10), new Vec3(10, 0, 10)));
            sim.face(player, 6, -2, 0);
            sim.setAttribute(player, "attack", 4);
            var engine = sim.engine();
            assertEquals(CastResult.ACCEPTED, engine.cast(player, null, field));
            sim.face(player, 0, 1, 0);
            sim.advance(5);
            assertEquals(0, engine.activeZones());
            assertEquals(100, engine.balance(player, "mana"));
            assertTrue(sim.pointEffects().getFirst().hold());
            sim.advance(1);
            assertEquals(85, engine.balance(player, "mana"));
            assertEquals(1, engine.activeZones());
            assertEquals(2, sim.pointEffects().size());
            assertEquals(sim.pointEffects().getFirst().point(), sim.pointEffects().getLast().point());
            assertEquals(1, engine.stacks(player, target, "frost_bind"));
            assertEquals(0, engine.stacks(player, ally, "frost_bind"));
            sim.move(player, 10, 1, 0);
            sim.advance(60);
            assertEquals(28, sim.health(target));
            assertEquals(java.util.List.of(6L, 26L, 46L), sim.boundaries().stream().map(SkillSimulation.Boundary::tick).toList());
            for (var boundary : sim.boundaries()) {
                assertEquals(sim.pointEffects().getFirst().point(), boundary.point());
                assertEquals(new dev.tickstage.skill.core.geometry.AreaShape.Cylinder(3, 4), boundary.shape());
            }
            assertEquals(40, sim.health(outside));
            assertEquals(20, sim.health(ally));
            assertEquals(3, sim.hits().size());
            assertEquals(0, engine.activeZones());
            assertEquals(0, engine.activeStatuses());
            assertTrue(sim.errors().isEmpty());
        }
    }

    @Test void spreadShotSplitsOnePaidReleaseIntoThreeIndependentDirections() throws Exception {
        var skill = skills().filter(s -> s.id().equals("spread_shot")).findFirst().orElseThrow();
        var pools = new ResourceCompiler().compile("resources.yml", Files.readString(resource("resources.yml")));
        try (var sim = new SkillSimulation(pools)) {
            var caster = sim.spawn("blue", 20, 0, 0, 0);
            sim.setAttribute(caster, "attack", 4);
            double side = Math.tan(Math.toRadians(12)) * 10;
            var left = sim.spawn("red", 20, side, 0, 10);
            var front = sim.spawn("red", 20, 0, 0, 10);
            var right = sim.spawn("red", 20, -side, 0, 10);
            assertEquals(CastResult.ACCEPTED, sim.engine().cast(caster, null, skill));
            sim.advance(3);
            assertEquals(0, sim.engine().activeProjectiles());
            assertEquals(100, sim.engine().balance(caster, "mana"));
            sim.face(caster, 0, 0, 1);
            sim.advance(1);
            assertEquals(3, sim.engine().activeProjectiles());
            assertEquals(88, sim.engine().balance(caster, "mana"));
            assertEquals(40, sim.engine().cooldownRemaining(caster, skill.id()));
            sim.advance(8);
            for (var id : java.util.List.of(left, front, right)) assertEquals(15, sim.health(id));
            assertEquals(3, sim.hits().size());
            assertEquals(0, sim.engine().activeProjectiles());
            assertTrue(sim.errors().isEmpty());
        }
    }

    @Test void healingTouchNeverDamagesOrHealsTheCasterInsteadOfTheSelectedTeammate() throws Exception {
        var ability = skills().filter(skill -> skill.id().equals("healing_touch")).findFirst().orElseThrow();
        var resources = new ResourceCompiler().compile("resources.yml", Files.readString(resource("resources.yml")));
        try (var sim = new SkillSimulation(resources)) {
            var owner = sim.spawn("blue", 20, 0, 0, 0);
            var ally = sim.spawn("blue", 20, 5, 0, 0);
            var enemy = sim.spawn("red", 20, 5, 0, 1);
            for (var actor : java.util.List.of(owner, ally))
                sim.damage(new dev.tickstage.skill.core.DamageRequest(enemy, actor, "hit", 14, "physical"));
            assertEquals(CastResult.INVALID_TARGET, sim.engine().cast(owner, enemy, ability));
            assertEquals(CastResult.ACCEPTED, sim.engine().cast(owner, ally, ability));
            sim.advance(9);
            assertEquals(6, sim.health(ally));
            sim.advance(1);
            assertEquals(10, sim.health(ally));
            sim.advance(20);
            assertEquals(12, sim.health(ally));
            sim.advance(20);
            assertEquals(14, sim.health(ally));
            assertEquals(6, sim.health(owner));
            assertTrue(sim.errors().isEmpty());
        }
    }

    @Test void bothFireSkillsApplyTheSameStackingMark() throws Exception {
        var registry = new HashMap<String, Skill>();
        skills().forEach(skill -> registry.put(skill.id(), skill));
        var resources = new ResourceCompiler().compile("resources.yml", Files.readString(resource("resources.yml")));
        try (var sim = new SkillSimulation(resources)) {
            var actor = sim.spawn("blue", 20, 0, 0, 0);
            var target = sim.spawn("red", 100, 5, 0, 0);
            var engine = sim.engine();
            assertEquals(CastResult.ACCEPTED, engine.cast(actor, target, registry.get("ember_bolt")));
            sim.advance(10);
            assertEquals(1, engine.stacks(actor, target, "ember"));
            assertEquals(CastResult.ACCEPTED, engine.cast(actor, null, registry.get("ember_wave")));
            assertEquals(2, engine.stacks(actor, target, "ember"));
            assertEquals(3, sim.hits().getFirst().request().amount());
            assertEquals(4, sim.hits().getLast().request().amount());
            assertEquals(CastResult.ACCEPTED, engine.cast(actor, target, registry.get("ember_mark")));
            assertEquals(3, engine.stacks(actor, target, "ember"));
            assertEquals(4, sim.hits().getLast().request().amount());
            assertTrue(sim.errors().isEmpty());
        }
    }

    @Test void emberWaveRechecksLiveManaAfterEachConfirmedHit() throws Exception {
        var wave = skills().filter(s -> s.id().equals("ember_wave")).findFirst().orElseThrow();
        var mana = new dev.tickstage.skill.core.resource.ResourceDefinition(100, 35, 0);
        try (var sim = new SkillSimulation(java.util.Map.of("mana", mana))) {
            var actor = sim.spawn("blue", 20, 0, 0, 0);
            for (int i = 1; i <= 4; i++) sim.spawn("red", 20, i, 0, 0);
            assertEquals(CastResult.ACCEPTED, sim.engine().cast(actor, null, wave));
            assertEquals(4, sim.hits().size());
            // 35 - 18 = 17. Only the first two hits start with less than 20.
            assertEquals(21, sim.engine().balance(actor, "mana"));
            assertTrue(sim.errors().isEmpty());
        }
    }

    @Test void frostStyleLocksThenDetonatesOnceAtTheOriginalLevel() throws Exception {
        var registry = new HashMap<String, Skill>();
        skills().forEach(skill -> registry.put(skill.id(), skill));
        var combo = new ComboCompiler().compile("frost_style",
                Files.readString(resource("combos/frost_style.yml")), registry.keySet());
        var inputs = new ComboEngine();
        var pools = new ResourceCompiler().compile("resources.yml", Files.readString(resource("resources.yml")));
        try (var sim = new SkillSimulation(pools)) {
            var owner = sim.spawn("blue", 20, 0, 0, 0);
            var enemy = sim.spawn("red", 50, 3, 0, 0);
            var engine = sim.engine();
            Predicate<String> cast = id -> engine.cast(owner, null, registry.get(id),
                    id.equals("frost_seal") ? 4 : 1) == CastResult.ACCEPTED;
            assertTrue(inputs.trigger(owner, combo, cast));
            for (int i = 0; i < 20; i++) {
                inputs.tick();
                sim.advance(1);
            }
            assertEquals(1, engine.stacks(owner, enemy, "frost_bind"));
            assertTrue(inputs.trigger(owner, combo, cast));
            sim.advance(3);
            assertEquals(36, sim.health(enemy));
            assertEquals(0, engine.activeZones());
            sim.advance(80);
            assertEquals(1, sim.hits().size());
            assertEquals(0, engine.activeControls());
            assertTrue(sim.errors().isEmpty());
        }
    }

    @Test void galeStyleBuffersTheSecondPressAndCutsInTheNewDirectionAfterMovement() throws Exception {
        var registry = new HashMap<String, Skill>();
        skills().forEach(skill -> registry.put(skill.id(), skill));
        var combo = new ComboCompiler().compile("gale_style",
                Files.readString(resource("combos/gale_style.yml")), registry.keySet());
        var combos = new ComboEngine();
        var buffer = new dev.tickstage.skill.core.RecoveryBuffer<String>();
        var resources = new ResourceCompiler().compile("resources.yml", Files.readString(resource("resources.yml")));
        try (var sim = new SkillSimulation(resources)) {
            var player = sim.spawn("blue", 20, 0, 0, 0);
            var front = sim.spawn("red", 20, 0, 0, 8);
            var side = sim.spawn("red", 20, 3, 0, 5);
            sim.face(player, 0, 0, 1);
            sim.setAttribute(player, "attack", 4);
            var engine = sim.engine();
            Predicate<String> cast = id -> engine.cast(player, null, registry.get(id)) == CastResult.ACCEPTED;
            assertTrue(combos.trigger(player, combo, cast));
            for (int tick = 1; tick <= 6; tick++) {
                combos.tick();
                sim.advance(1);
                buffer.tick((actor, skill) -> {
                    assertEquals(skill, combos.next(actor, combo));
                    assertTrue(combos.trigger(actor, combo, cast));
                });
                if (tick == 2) {
                    var next = combos.next(player, combo);
                    var result = engine.cast(player, null, registry.get(next));
                    assertTrue(buffer.offer(player, next, result, engine.recoveryRemaining(player), 4));
                }
                if (tick == 4) sim.face(player, 1, 0, 0);
                if (tick < 6) assertTrue(sim.hits().isEmpty());
            }
            assertEquals(new Vec3(0, 0, 5), sim.point(player));
            assertEquals(20, sim.health(front));
            assertEquals(12, sim.health(side));
            assertEquals("gale_step", combos.next(player, combo));
            assertEquals(0, buffer.size());
            assertTrue(sim.errors().isEmpty());
        }
    }

    @Test void thunderStyleRespectsRecoveryAndRetriesTheSameStep() throws Exception {
        var registry = new HashMap<String, Skill>();
        skills().forEach(skill -> registry.put(skill.id(), skill));
        var combo = new ComboCompiler().compile("thunder_style",
                Files.readString(resource("combos/thunder_style.yml")), registry.keySet());
        var combos = new ComboEngine();
        var resources = new ResourceCompiler().compile("resources.yml", Files.readString(resource("resources.yml")));
        try (var sim = new SkillSimulation(resources)) {
            var player = sim.spawn("blue", 20, 0, 0, 0);
            var target = sim.spawn("red", 100, 5, 0, 0);
            sim.setAttribute(player, "attack", 2);
            Predicate<String> cast = id -> {
                Skill skill = registry.get(id);
                return sim.engine().cast(player, skill.selfTarget() || skill.needsNoEntity() ? null : target, skill) == CastResult.ACCEPTED;
            };
            assertTrue(combos.trigger(player, combo, cast));
            assertEquals("flash_cut", combos.next(player, combo));
            combos.tick();
            sim.advance(1);
            assertTrue(combos.trigger(player, combo, cast));
            for (int i = 0; i < 6; i++) {
                combos.tick();
                sim.advance(1);
            }
            assertFalse(combos.trigger(player, combo, cast));
            assertEquals("storm_field", combos.next(player, combo));
            for (int i = 0; i < 4; i++) {
                combos.tick();
                sim.advance(1);
            }
            assertTrue(combos.trigger(player, combo, cast));
            assertEquals(0, combos.size());
            assertEquals(1, sim.engine().activeZones());
            assertEquals("sweeping_arc", combos.next(player, combo));
            assertTrue(sim.errors().isEmpty());
        }
    }

    @Test void flashCutUsesThePostDashPositionAndKnockbackOnlyOnDamage() throws Exception {
        var cut = skills().filter(s -> s.id().equals("flash_cut")).findFirst().orElseThrow();
        for (boolean wall : new boolean[]{false, true}) {
            try (var sim = new SkillSimulation()) {
                var actor = sim.spawn("blue", 20, 0, 0, 0);
                var target = sim.spawn("red", 20, 8, 0, 0);
                sim.setAttribute(actor, "attack", 2);
                if (wall) sim.projectileWorld().addObstacle(new Aabb(new Vec3(3, -1, -1), new Vec3(4, 1, 1)));
                sim.engine().cast(actor, target, cut);
                sim.advance(4);
                assertEquals(20, sim.health(target));
                sim.advance(5);
                assertEquals(wall ? 20 : 13, sim.health(target));
                assertEquals(wall ? 8 : 10, sim.point(target).x(), 1e-8);
                assertTrue(sim.errors().isEmpty());
            }
        }
    }
}
