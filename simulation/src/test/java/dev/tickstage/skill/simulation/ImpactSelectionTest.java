package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.compiler.StatusCompiler;
import dev.tickstage.skill.core.*;
import dev.tickstage.skill.core.projectile.Aabb;
import dev.tickstage.skill.core.projectile.Vec3;
import java.util.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static dev.tickstage.skill.simulation.SkillSimulation.Role.*;
import static org.junit.jupiter.api.Assertions.*;

class ImpactSelectionTest {
    private final SkillSimulation sim = new SkillSimulation(Map.of(), new CombatLimits(8, 12, 2));
    private final SkillEngine engine = sim.engine();
    private final UUID caster = sim.spawn("red", 100, 0, 1, 0);
    private final Set<UUID> allowed = new HashSet<>();
    private final UUID first = player(6, 100, 100);
    private final SkillCompiler compiler = new SkillCompiler(Map.of("mark",
            new StatusCompiler().compile("mark", "id: mark\nduration: 8s\nmaxStacks: 3")));
    private boolean live = true;

    ImpactSelectionTest() { sim.setRole(caster, MONSTER); }

    private UUID player(double x, int max, int health) {
        var id = sim.spawn("blue", max, health, x, 1, 0);
        sim.setRole(id, PLAYER);
        allowed.add(id);
        return id;
    }

    @AfterEach void close() {
        sim.close();
        assertTrue(sim.errors().isEmpty(), sim.errors()::toString);
    }

    private Skill shot(int pierce) {
        return compiler.compile("test", """
                id: test:shot
                target: {type: mob_player, range: 20}
                fragments:
                  shatter:
                    - area: {at: point, target: mob_players, radius: 3, effects: [{damage: 3}]}
                    - zone:
                        at: point
                        target: mob_players
                        radius: 3
                        duration: 5t
                        interval: 2t
                        fx: tickstage:boundary
                        onExpire: [{damage: 7}]
                release:
                  - projectile:
                      target: mob_players
                      range: 15
                      speed: 20
                      turnRate: 6
                      radius: 0.5
                      pierce: %d
                      onHit: [{call: shatter}]
                """.formatted(pierce));
    }

    private CastResult launch(int pierce) {
        return engine.castChecked(caster, first, shot(pierce), 1, () -> live, allowed::contains);
    }

    private void run(String action) {
        var skill = compiler.compile("test", "id: test:select\ntarget: self\nrelease: [{" + action + "}]");
        assertEquals(CastResult.ACCEPTED, engine.castChecked(caster, null, skill, 1, () -> live, allowed::contains));
    }

    @Test void directImpactAndDelayedZoneStayAtTheCollision() {
        var second = player(8, 100, 100);
        assertEquals(CastResult.ACCEPTED, launch(0));
        var cast = engine.lastCast(caster);
        sim.advance(6);
        assertEquals(97, sim.health(first));
        assertEquals(97, sim.health(second));
        assertEquals(1, engine.activeZones());
        assertEquals(1, engine.status(cast).zones());
        assertEquals(5.5, sim.boundaries().getFirst().point().position().x(), .0001);
        sim.move(first, 18, 1, 0);
        sim.advance(5);
        assertEquals(97, sim.health(first));
        assertEquals(90, sim.health(second));
        assertEquals(0, engine.status(cast).zones());
    }

    @Test void permitChangesSuppressSecondaryRecipientsAndRetirementCancelsFields() {
        var protectedPlayer = player(7, 100, 100);
        allowed.remove(protectedPlayer);
        assertEquals(CastResult.ACCEPTED, launch(0));
        sim.advance(6);
        assertEquals(100, sim.health(protectedPlayer));
        allowed.remove(first);
        sim.advance(6);
        assertEquals(97, sim.health(first));
        allowed.add(first);
        assertEquals(CastResult.ACCEPTED, launch(0));
        sim.advance(6);
        assertEquals(1, engine.retireSkills(Set.of("test:shot")));
        sim.advance(6);
        assertEquals(94, sim.health(first));
        assertEquals(100, sim.health(protectedPlayer));
    }

    @Test void piercingReservesAllFieldsAndReleasesUnusedSlots() {
        assertEquals(CastResult.CAPACITY, launch(2));
        assertEquals(CastResult.ACCEPTED, launch(1));
        assertEquals(CastResult.CAPACITY, launch(0));
        sim.advance(6);
        assertEquals(1, engine.activeZones());
        assertEquals(CastResult.CAPACITY, launch(0));
        sim.advance(11);
        assertEquals(CastResult.ACCEPTED, launch(1));
        assertTrue(engine.clearCast(engine.lastCast(caster)));
        assertEquals(CastResult.ACCEPTED, launch(1));
        live = false;
        sim.advance(1);
        live = true;
        assertEquals(CastResult.ACCEPTED, launch(1));
    }

    @Test void eachPiercingContactGetsItsOwnBoundedField() {
        var other = player(12, 100, 100);
        assertEquals(CastResult.ACCEPTED, launch(1));
        sim.advance(18);
        assertEquals(90, sim.health(first));
        assertEquals(90, sim.health(other));
        assertEquals(0, engine.activeZones());
        assertEquals(0, engine.activeProjectiles());
    }

    @Test void blockedShotCreatesNoFieldAndReleasesItsReservation() {
        assertEquals(CastResult.ACCEPTED, launch(1));
        sim.projectileWorld().addObstacle(new Aabb(new Vec3(2,0,-2), new Vec3(3,3,2)));
        sim.advance(8);
        assertEquals(100, sim.health(first));
        assertEquals(0, engine.activeZones());
        assertEquals(0, engine.activeProjectiles());
        assertEquals(CastResult.INVALID_TARGET, launch(1));
    }

    @Test void farthestAppliesRoleAndAuthorizationBeforeLimit() {
        var far = player(11, 100, 100);
        var denied = player(13, 100, 100);
        var monster = player(14, 100, 100);
        sim.setRole(monster, MONSTER);
        allowed.remove(denied);
        run("area: {at: caster, target: mob_players, radius: 16, sort: farthest, limit: 1, effects: [{damage: 6}]}");
        assertEquals(94, sim.health(far));
        for (var id : List.of(first, denied, monster)) assertEquals(100, sim.health(id));
    }

    @Test void leastHealthRanksPercentageThenDistanceAndZoneResamples() {
        var weak = player(9, 400, 120);
        var small = player(7, 40, 20);
        var tie = player(10, 400, 120);
        run("zone: {at: caster, target: mob_players, radius: 16, sort: lowestHealth, limit: 1, duration: 5t, interval: 2t, onPulse: [{damage: 5}]}");
        sim.advance(2);
        assertEquals(115, sim.health(weak));
        allowed.remove(weak);
        sim.advance(2);
        assertEquals(115, sim.health(tie));
        assertEquals(20, sim.health(small));
        assertEquals(100, sim.health(first));
    }

    @Test void stackPredicatePrecedesNearestLimitAndIsEvaluatedAgain() {
        var far = player(10, 100, 100);
        run("area: {at: caster, target: mob_players, radius: 16, sort: farthest, limit: 1, effects: [{status: {id: mark, stacks: 2}}]}");
        run("zone: {at: caster, target: mob_players, radius: 16, where: 'target.stacks(mark) >= 2', limit: 1, duration: 6t, interval: 2t, onPulse: [{damage: 5}, {removeStatus: mark}]}");
        sim.advance(6);
        assertEquals(95, sim.health(far));
        assertEquals(100, sim.health(first));
    }

    @Test void filtersUseNormalEnemySelectionWithoutOptingIntoMobPve() {
        var far = player(10, 100, 90);
        run("area: {at: caster, radius: 16, where: 'target.health < target.max_health', limit: 1, effects: [{damage: 6}]}");
        assertEquals(84, sim.health(far));
        assertEquals(100, sim.health(first));
    }

    @Test void invalidImpactContextsAndUnboundedRecursionFailCompilation() {
        for (var child : List.of("zone: {radius: 3, duration: 1s, interval: 1t, onPulse: [{damage: 1}]}",
                "area: {at: point, radius: 2, effects: [{damage: 3}]}",
                "projectile: {speed: 20, range: 10, onHit: [{damage: 1}]}",
                "delay: 2t",
                "area: {at: point, target: mob_players, radius: 3, where: 'target.stacks(missing) > 0', effects: [{damage: 1}]}",
                "area: {at: point, target: mob_players, radius: 3, sort: invalid, effects: [{damage: 1}]}")) {
            assertThrows(IllegalArgumentException.class, () -> compiler.compile("bad",
                    "id: test:bad\ntarget: aim\nrelease: [{projectile: {target: mob_players, speed: 20, range: 10, onHit: [{" + child + "}]}}]"), child);
        }
    }
}
