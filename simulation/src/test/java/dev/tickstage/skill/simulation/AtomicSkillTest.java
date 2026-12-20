package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.core.*;
import dev.tickstage.skill.core.projectile.Aabb;
import dev.tickstage.skill.core.projectile.Vec3;
import java.util.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static dev.tickstage.skill.simulation.SkillSimulation.Role.*;
import static org.junit.jupiter.api.Assertions.*;

class AtomicSkillTest {
    private final SkillSimulation sim = SkillSimulation.builtin(17);
    private final SkillEngine engine = sim.engine();
    private final UUID boss = sim.spawn("red", 100, 100, 0, 1, 0);
    private final Set<UUID> allowed = new HashSet<>();
    private boolean live = true;
    private final UUID player = player(6);

    AtomicSkillTest() { sim.setRole(boss, MONSTER); }

    private UUID player(double x) {
        var id = sim.spawn("blue", 100, x, 1, 0);
        sim.setRole(id, PLAYER);
        allowed.add(id);
        return id;
    }

    @AfterEach void close() {
        sim.close();
        assertTrue(sim.errors().isEmpty(), sim.errors()::toString);
    }

    private Skill compile(String target, String release) {
        return new SkillCompiler().compile("atomic", "id: sample\ntarget: " + target + "\nrelease: " + release);
    }

    private void cast(Skill skill) {
        assertTrue(skill.targetsPlayersFromMob());
        assertEquals(CastResult.ACCEPTED, engine.castChecked(boss, null, skill, 1, () -> live, allowed::contains));
    }

    private void startTower() {
        sim.projectileWorld().addObstacle(new Aabb(new Vec3(-20,-1,-20), new Vec3(20,0,20)));
        sim.face(boss, 6, -1, 0);
        var point = sim.pickGround(boss, 12).orElseThrow();
        var skill = compile("point", """

                  - zone:
                      at: point
                      target: mob_players
                      sight: false
                      shape: cylinder
                      height: 6
                      radius: 2
                      duration: 5t
                      interval: 2t
                      onResolve:
                        min: 2
                        members: [{damage: "36 / zone.count"}]
                        otherwise: {at: point, target: mob_players, radius: 18, sight: false, effects: [{damage: 45}]}
                      onExpire: [{damage: 1}]
                """);
        assertEquals(CastResult.ACCEPTED, engine.castAtChecked(boss, point, skill, 1, () -> live, allowed::contains));
    }

    @Test void towerCountsOnlyAuthorizedPlayersAndPreservesPerMemberExpiry() {
        var second = player(7);
        var denied = player(5);
        var outside = player(12);
        startTower();
        allowed.remove(denied);
        sim.advance(7);
        assertEquals(81, sim.health(player));
        assertEquals(81, sim.health(second));
        assertEquals(100, sim.health(denied));
        assertEquals(100, sim.health(outside));
        assertEquals(0, engine.activeZones());
    }

    @Test void emptyTowerStillResolvesOnce() {
        sim.move(player, 12, 1, 0);
        startTower();
        sim.advance(10);
        assertEquals(55, sim.health(player));
    }

    @Test void insufficientMembersTriggerOneFallbackAndOneExpiry() {
        var outside = player(12);
        startTower();
        sim.advance(5);
        assertEquals(54, sim.health(player));
        assertEquals(55, sim.health(outside));
    }

    @Test void revokedOwnerNeverResolvesEvenAnEmptyTower() {
        sim.move(player, 12, 1, 0);
        startTower();
        live = false;
        sim.advance(2);
        live = true;
        sim.advance(6);
        assertEquals(100, sim.health(player));
        assertEquals(0, engine.activeZones());
    }

    @Test void cancelledZoneIsNotAnExpiry() {
        startTower();
        engine.retireSkills(Set.of("sample"));
        sim.advance(6);
        assertEquals(100, sim.health(player));
        assertEquals(0, engine.activeZones());
    }

    @Test void delayedAimFreezesAndRechecksRecipientsAndOwner() {
        var skill = compile("aim", """

                  - timeline:
                      - at: 0t
                        effects: [{telegraph: {at: caster, shape: sector, radius: 12, height: 6, angle: 80}}]
                      - at: 3t
                        effects: [{area: {at: caster, target: mob_players, shape: sector, radius: 12, height: 6, angle: 80, effects: [{damage: 4}]}}]
                  - repeat: {count: 3, interval: 3t, effects: [{area: {at: caster, target: mob_players, radius: 9, effects: [{damage: 2}]}}]}
                """);
        cast(skill);
        assertEquals(1, sim.warnings().size());
        sim.face(boss, -1, 0, 0);
        sim.advance(3);
        assertEquals(94, sim.health(player));
        allowed.clear();
        sim.advance(3);
        assertEquals(94, sim.health(player));
        allowed.add(player);
        live = false;
        sim.advance(4);
        assertEquals(94, sim.health(player));
    }

    @Test void delayedOwnerRevocationCancelsTheRestOfTheTimeline() {
        cast(compile("self", "[{delay: 2t}, {area: {at: caster, target: mob_players, radius: 9, effects: [{damage: 4}]}}, {delay: 2t}, {area: {at: caster, target: mob_players, radius: 9, effects: [{damage: 4}]}}]"));
        live = false;
        sim.advance(2);
        live = true;
        sim.advance(4);
        assertEquals(100, sim.health(player));
        assertEquals(CastStatus.Phase.FAILED, engine.status(engine.lastCast(boss)).phase());
    }

    @Test void targetedCounterRequiresPermittedPlayerAtEachHit() {
        var skill = compile("{type: mob_player, range: 12}", "[{damage: 5}, {delay: 2t}, {damage: 3}]");
        var monster = player(7);
        sim.setRole(monster, MONSTER);
        assertEquals(CastResult.INVALID_TARGET, engine.castChecked(boss, monster, skill, 1, () -> live, allowed::contains));
        assertEquals(CastResult.ACCEPTED, engine.castChecked(boss, player, skill, 1, () -> live, allowed::contains));
        allowed.clear();
        sim.advance(3);
        assertEquals(95, sim.health(player));
        assertEquals(100, sim.health(monster));
    }

    @Test void explicitPlayerProjectileIgnoresProtectedCollider() {
        var protectedActor = player(3);
        allowed.remove(protectedActor);
        cast(compile("aim", "[{projectile: {target: mob_players, range: 12, speed: 20, onHit: [{damage: 9}]}}]"));
        sim.advance(12);
        assertEquals(91, sim.health(player));
        assertEquals(100, sim.health(protectedActor));
    }

    @Test void projectileStopsWhenCasterIsRevoked() {
        cast(compile("aim", "[{projectile: {target: mob_players, range: 12, speed: 20, onHit: [{damage: 9}]}}]"));
        sim.advance(2);
        live = false;
        sim.advance(1);
        live = true;
        sim.advance(8);
        assertEquals(0, engine.activeProjectiles());
        assertEquals(100, sim.health(player));
    }

    @Test void resolverScopeAndBoundariesAreChecked() {
        assertThrows(IllegalArgumentException.class, () -> compile("{type: mob_player}", "[{damage: 'zone.count'}]"));
        assertThrows(IllegalArgumentException.class, () -> compile("point", "[{zone: {at: point, target: mob_players, radius: 2, duration: 4t, interval: 2t, onResolve: {min: 2, members: [{damage: 1}], otherwise: {at: point, radius: 5, effects: [{damage: 4}]}}}}]"));
        assertThrows(IllegalArgumentException.class, () -> compile("aim", "[{repeat: {count: 64, interval: 1t, effects: [{area: {at: caster, target: mob_players, limit: 64, radius: 9, effects: [{damage: 2}]}}]}}]"));
    }
}
