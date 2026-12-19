package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.core.Skill;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static dev.tickstage.skill.core.CastResult.ACCEPTED;
import static org.junit.jupiter.api.Assertions.*;

class VariableIntegrationTest {
    private final SkillSimulation sim = new SkillSimulation();
    private final UUID caster = sim.spawn("blue", 100, 0, 0, 0);
    private final UUID target = sim.spawn("red", 100, 6, 0, 0);

    @AfterEach void close() {
        try (sim) {
            assertTrue(sim.errors().isEmpty(), () -> sim.errors().toString());
        }
    }

    private static Skill skill(String id, String actions) {
        return new SkillCompiler().compile(id + ".yml", "id: " + id + "\nrelease:\n" + actions.indent(2));
    }

    private void cast(UUID actor, Skill skill) {
        assertEquals(ACCEPTED, sim.engine().cast(actor, target, skill));
    }

    private List<Double> damage() {
        return sim.hits().stream().map(SkillSimulation.Hit::healthLost).toList();
    }

    @Test void delayedBranchSeesSignedWritesFromThisCastOnly() {
        var delayed = skill("arc:delayed", """
                - add: {key: var.cast.power, value: -3}
                - delay: 2t
                - add: {key: var.cast.power, value: "skill.level * 8"}
                - if: "var.cast.power == 5"
                  then: [{damage: "var.cast.power * 2"}]
                  else: [{damage: 1}]
                """);
        cast(caster, delayed);
        sim.advance(1);
        assertTrue(sim.hits().isEmpty());
        sim.advance(1);
        assertEquals(List.of(10d), damage());
        cast(caster, delayed);
        sim.advance(2);
        assertEquals(List.of(10d, 10d), damage());
        assertEquals(List.of(2L, 4L), sim.hits().stream().map(SkillSimulation.Hit::tick).toList());
        assertEquals(0, sim.engine().pendingTasks());
    }

    @Test void ownerReadsAreSharedOnlyWithinTheSameActorAndNamespace() {
        var other = sim.spawn("blue", 100, 0, 0, 1);
        var charge = skill("arc:charge", "- add: {key: var.owner.charge, value: 5}");
        String probe = """
                - if: "var.owner.charge > 0"
                  then: [{damage: "var.owner.charge + 2"}]
                  else: [{damage: 1}]
                """;
        var fire = skill("arc:fire", probe);
        cast(caster, charge);
        cast(caster, skill("ice:fire", probe));
        cast(other, fire);
        cast(caster, fire);
        cast(other, charge);
        sim.engine().detach(caster);
        cast(caster, fire);
        cast(other, fire);
        sim.engine().forget(other);
        cast(other, fire);
        assertEquals(List.of(1d, 1d, 7d, 1d, 7d, 1d), damage());
    }

    @Test void eachProjectileCapturesTheCastAndOwnerValuesAtLaunch() {
        var volley = skill("arc:volley", """
                - set: {key: var.cast.power, value: 2}
                - set: {key: var.owner.bonus, value: 3}
                - projectile: {speed: 20, range: 10, onHit: [{damage: "var.cast.power + var.owner.bonus"}]}
                - delay: 1t
                - set: {key: var.cast.power, value: 5}
                - set: {key: var.owner.bonus, value: 7}
                - projectile: {speed: 20, range: 10, onHit: [{damage: "var.cast.power + var.owner.bonus"}]}
                """);
        cast(caster, volley);
        sim.advance(1);
        assertEquals(0, sim.engine().activeCasts());
        assertEquals(2, sim.engine().activeProjectiles());
        cast(caster, skill("arc:clear", "- set: {key: var.owner.bonus, value: 0}"));
        sim.advance(10);
        assertEquals(List.of(5d, 12d), damage());
        assertEquals(0, sim.engine().activeProjectiles());
    }

    @Test void objectReadsAndWritesWithoutAnObjectFailBeforeExecution() {
        for (String action : List.of(
                "- set: {key: var.object.hits, value: 1}",
                "- add: {key: var.cast.x, value: var.object.hits}",
                "- damage: var.object.hits",
                "- if: 'var.object.hits > 0'\n  then: [{damage: 1}]",
                "- projectile: {speed: 20, range: 10, onHit: [{damage: var.object.hits}]}")) {
            var error = assertThrows(IllegalArgumentException.class, () -> skill("bad", action), action);
            assertTrue(error.getMessage().contains("Object variable outside object context"), error::getMessage);
        }
    }
}
