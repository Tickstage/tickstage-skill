package dev.tickstage.skill.simulation;

import dev.tickstage.skill.core.geometry.AreaTarget;
import dev.tickstage.skill.core.geometry.AreaQuery;
import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.compiler.StatusCompiler;
import dev.tickstage.skill.core.DamageRequest;
import dev.tickstage.skill.core.geometry.AreaShape;
import dev.tickstage.skill.core.projectile.Aabb;
import dev.tickstage.skill.core.projectile.Vec3;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static dev.tickstage.skill.core.CastResult.ACCEPTED;
import static org.junit.jupiter.api.Assertions.*;

class PartyIntegrationTest {
    private final SkillSimulation sim = new SkillSimulation();
    private final UUID owner = sim.spawn("blue", 30, 0, 0, 0);
    private final UUID attacker = sim.spawn("red", 30, 0, 0, 1);
    private final UUID friend = sim.spawn("blue", 30, 2, 0, 0);
    private final UUID other = sim.spawn("blue", 30, -2, 0, 0);
    private final SkillCompiler compiler = new SkillCompiler();

    private void wound(UUID id) {
        sim.damage(new DamageRequest(attacker, id, "hit", 15, "physical"));
    }

    @Test void healingLogDistinguishesAttemptedAndEffectiveHealthWithoutSyntheticHits() {
        var injured = sim.spawn("blue", 30, 27, 1, 0, 0);
        sim.heal(owner, injured, 7);
        var snapshot = sim.heals();
        sim.heal(owner, injured, 4);
        assertEquals(List.of(new SkillSimulation.Heal(0, owner, injured, 7, 3)), snapshot);
        assertEquals(0, sim.heals().getLast().restored());
        assertTrue(sim.hits().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> sim.spawn("blue", 30, 31, 1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> sim.spawn("blue", 30, 0, 1, 0, 0));
    }

    @Test void paymentAndDelayedHealingRequireAVisibleTeammateAtExecution() {
        var mana = new dev.tickstage.skill.core.resource.ResourceDefinition(20, 20, 0);
        try (var world = new SkillSimulation(Map.of("mana", mana))) {
            var healer = world.spawn("a", 30, 0, 0, 0);
            var ally = world.spawn("a", 30, 3, 0, 0);
            var enemy = world.spawn("b", 30, 1, 0, 0);
            world.damage(new DamageRequest(enemy, ally, "hit", 15, "physical"));
            var skill = compiler.compile("aid", """
                    id: aid
                    target: {type: ally, range: 4}
                    cost: {mana: 5}
                    cast: {duration: 2t}
                    cooldown: 10t
                    release:
                      - heal: {amount: 3, target: target}
                      - delay: 3t
                      - heal: {amount: 7, target: target}
                    """);
            var engine = world.engine();
            for (var invalid : List.of(healer, enemy))
                assertEquals(dev.tickstage.skill.core.CastResult.INVALID_TARGET, engine.cast(healer, invalid, skill));
            assertEquals(ACCEPTED, engine.cast(healer, ally, skill));
            world.setTeam(ally, "b");
            world.advance(2);
            assertEquals(20, engine.balance(healer, "mana"));
            assertEquals(0, engine.cooldownRemaining(healer, "aid"));
            world.setTeam(ally, "a");
            assertEquals(ACCEPTED, engine.cast(healer, ally, skill));
            world.projectileWorld().addObstacle(new Aabb(new Vec3(1, -1, -1), new Vec3(2, 1, 1)));
            world.advance(2);
            assertEquals(20, engine.balance(healer, "mana"));
            world.projectileWorld().clearObstacles();
            assertEquals(ACCEPTED, engine.cast(healer, ally, skill));
            world.advance(2);
            assertEquals(18, world.health(ally));
            world.move(ally, 8, 0, 0);
            world.advance(4);
            assertEquals(18, world.health(ally));
            assertEquals(15, engine.balance(healer, "mana"));
            assertEquals(0, engine.activeCasts());
            assertTrue(world.errors().isEmpty());
        }
    }

    @Test void spatialIndexAndLinearQueryAgreeOnOcclusionTiesAndSelfLimit() {
        var shape = new AreaShape.Sphere(5);
        sim.projectileWorld().addObstacle(new Aabb(new Vec3(-1.2, -1, -1), new Vec3(-1, 1, 1)));
        for (int pass = 0; pass < 2; pass++) {
            assertEquals(List.of(owner), sim.areas().select(search(owner, owner, owner, shape, 1, true, AreaTarget.PARTY)));
            assertEquals(List.of(friend), sim.areas().select(search(owner, owner, owner, shape, 3, true, AreaTarget.ALLIES)));
            assertEquals(List.of(friend, other), sim.areas().select(search(owner, owner, owner, shape, 3, false, AreaTarget.ALLIES)));
            assertEquals(List.of(attacker), sim.areas().select(search(owner, owner, owner, shape, 3, false, AreaTarget.ENEMIES)));
            for (int i = 0; i < 80; i++) sim.spawn("blue", 20, i + 20, 0, 0);
        }
    }

    @Test void alliesExcludeCasterEvenWhenTheAreaIsCenteredOnAnEnemy() {
        wound(owner);
        wound(friend);
        wound(other);
        var skill = compiler.compile("aid", """
                id: aid
                release:
                  - area: {at: target, target: allies, radius: 3, limit: 1, effects: [{heal: {amount: 5, target: target}}]}
                """);
        assertEquals(ACCEPTED, sim.engine().cast(owner, attacker, skill));
        assertEquals(15, sim.health(owner));
        assertEquals(20, sim.health(friend));
        assertEquals(15, sim.health(other));
        assertEquals(30, sim.health(attacker));
    }

    @Test void changingTeamsDoesNotGrantExitRewardsOrFuturePulsesToFormerMembers() {
        wound(owner);
        wound(friend);
        wound(other);
        var circle = compiler.compile("circle", """
                id: circle
                target: self
                release:
                  - zone:
                      key: circle
                      target: party
                      radius: 5
                      duration: 6t
                      interval: 2t
                      onEnter: [{heal: {amount: 1, target: target}}]
                      onPulse: [{heal: {amount: 2, target: target}}]
                      onExit: [{heal: {amount: 4, target: target}}]
                      onExpire: [{heal: {amount: 3, target: target}}]
                """);
        assertEquals(ACCEPTED, sim.engine().cast(owner, null, circle));
        sim.setTeam(friend, "red");
        sim.move(other, 8, 0, 0);
        sim.advance(2);
        assertEquals(16, sim.health(friend));
        assertEquals(20, sim.health(other));
        assertEquals(18, sim.health(owner));
        sim.setTeam(friend, "blue");
        sim.advance(2);
        assertEquals(19, sim.health(friend));
        sim.setTeam(friend, "red");
        assertTrue(sim.engine().endZone(owner, "circle", true));
        assertEquals(23, sim.health(owner));
        assertEquals(19, sim.health(friend));
        assertTrue(sim.errors().isEmpty());
    }

    @Test void friendlyStatusUsesTheOriginalCasterAsItsSourceAndExpiresNormally() {
        var buff = new StatusCompiler().compile("ward", """
                id: ward
                duration: 3t
                modifiers: [{attribute: attack, add: 2}]
                controls: [block_projectiles]
                """);
        var skill = new SkillCompiler(Map.of("ward", buff)).compile("ward", """
                id: share
                target: self
                release: [{area: {target: allies, radius: 5, effects: [{status: ward}]}}]
                """);
        sim.setAttribute(friend, "attack", 1);
        assertEquals(ACCEPTED, sim.engine().cast(owner, null, skill));
        assertEquals(1, sim.engine().stacks(owner, friend, "ward"));
        assertEquals(0, sim.engine().stacks(owner, attacker, "ward"));
        assertEquals(0, sim.engine().stacks(owner, owner, "ward"));
        assertEquals(3, sim.engine().attributes().get(friend, "attack"));
        sim.advance(3);
        assertEquals(1, sim.engine().attributes().get(friend, "attack"));
    }

    private static AreaQuery.Search search(UUID caster, UUID center, UUID aim, AreaShape shape,
                                           int limit, boolean sight, AreaTarget target) {
        return new AreaQuery.Search(caster, center, aim, null, null, shape, limit, sight, target, AreaQuery.Sort.NEAREST, id -> true);
    }
}
