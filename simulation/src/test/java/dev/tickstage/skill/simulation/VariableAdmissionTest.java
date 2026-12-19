package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.core.CombatLimits;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.resource.ResourceDefinition;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static dev.tickstage.skill.core.CastResult.*;
import static org.junit.jupiter.api.Assertions.*;

class VariableAdmissionTest {
    private static final String SPAWN = "- spawn: {group: orb, count: 1, lifetime: 8t, initial: idle, verbs: {recall: home}}";
    private final SkillSimulation sim = new SkillSimulation(Map.of("mana", new ResourceDefinition(20, 20, 0)),
            new CombatLimits(10, 10, 10, 12, 12, 1));
    private final UUID actor = sim.spawn("team", 100, 0, 0, 0);

    @AfterEach void close() { sim.close(); }

    private Skill skill(String id, String options, String actions) {
        return new SkillCompiler().compile("test.yml", "id: test:" + id + "\ntarget: self\n" + options
                + "\nrelease:\n" + actions.indent(2));
    }

    private void verifyAtomicRejection(Skill skill) {
        var engine = sim.engine();
        assertEquals(VARIABLE_ERROR, engine.cast(actor, null, skill));
        assertEquals(0, engine.activeObjects());
        assertEquals(0, engine.activeCasts());
        assertEquals(1, engine.releases()); // Only the initial setup skill ran.
        assertEquals(0, engine.cooldownRemaining(actor, skill.id()));
        assertEquals(0, engine.recoveryRemaining(actor));
        assertEquals(20, engine.balance(actor, "mana"));
        var read = skill("read", "", "- set: {key: var.cast.snapshot, value: var.owner.k0}\n" + SPAWN);
        assertEquals(ACCEPTED, engine.cast(actor, null, read));
        assertEquals(1d, engine.objects(actor, "orb").getFirst().values().get("snapshot"));
    }

    @Test void overflowRollsBackEarlierOwnerWritesAndSkipsPayment() {
        var setup = skill("setup", "", """
                - set: {key: var.owner.k0, value: 1}
                - set: {key: var.owner.high, value: 1000000000}
                """);
        assertEquals(ACCEPTED, sim.engine().cast(actor, null, setup));
        verifyAtomicRejection(skill("grow", "cost: {mana: 3}\ncooldown: 2t\nrecovery: {duration: 2t}", """
                - add: {key: var.owner.k0, value: 5}
                - add: {key: var.owner.high, value: 1}
                """ + SPAWN));
    }

    @Test void sixtyFifthKeyCannotLeaveAChargedEmptySummon() {
        StringBuilder fill = new StringBuilder();
        for (int i = 0; i < 64; i++)
            fill.append("- set: {key: var.owner.k").append(i).append(", value: 1}\n");
        assertEquals(ACCEPTED, sim.engine().cast(actor, null, skill("setup", "", fill.toString())));
        verifyAtomicRejection(skill("grow", "cost: {mana: 3}\ncooldown: 2t", """
                - set: {key: var.owner.k0, value: 5}
                - set: {key: var.owner.extra, value: 1}
                """ + SPAWN));
    }

    @Test void rejectedPaymentDoesNotPublishAndSuccessfulWritesRunOnlyOnce() {
        var refused = skill("expensive", "cost: {mana: 21}", "- set: {key: var.owner.n, value: 10}\n" + SPAWN);
        assertEquals(INSUFFICIENT_RESOURCE, sim.engine().cast(actor, null, refused));
        var accepted = skill("cheap", "cost: {mana: 1}", """
                - add: {key: var.owner.n, value: 1}
                - set: {key: var.cast.snapshot, value: var.owner.n}
                """ + SPAWN);
        assertEquals(ACCEPTED, sim.engine().cast(actor, null, accepted));
        assertEquals(1d, sim.engine().objects(actor, "orb").getFirst().values().get("snapshot"));
        assertEquals(19, sim.engine().balance(actor, "mana"));
    }

    @Test void budgetAppliesAtReleaseAndAuthorizationPrecedesObjectQueries() {
        var engine = sim.engine();
        var command = skill("recall", "", "- command: {group: orb, verb: recall}");
        assertEquals(NOT_AUTHORIZED, engine.castChecked(actor, null, command, 1, () -> false));
        var spawn = skill("summon", "", SPAWN);
        assertEquals(ACCEPTED, engine.cast(actor, null, spawn));
        assertEquals(NOT_AUTHORIZED, engine.castChecked(actor, null, spawn, 1, () -> false));
        assertEquals(0, engine.capacityRejections());
        assertEquals(ACCEPTED, engine.cast(actor, null, skill("delayed", "cast: {duration: 1t}", SPAWN)));
        sim.advance(1);
        assertEquals(2, engine.activeObjects());
        assertEquals(CAPACITY, engine.cast(actor, null, spawn));
    }
}
