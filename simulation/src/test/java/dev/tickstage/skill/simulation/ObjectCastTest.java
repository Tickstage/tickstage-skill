package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.core.CombatLimits;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.object.ObjectEvent;
import dev.tickstage.skill.core.resource.ResourceDefinition;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static dev.tickstage.skill.core.CastResult.*;
import static org.junit.jupiter.api.Assertions.*;

class ObjectCastTest {
    private static final String SUMMON = """
            id: blades
            target: self
            cost: {mana: 2}
            release:
              - set: {key: var.cast.power, value: 3}
              - spawn: {group: swords, count: 12, lifetime: 5t, initial: hover, verbs: {recall: returning}}
              - add: {key: var.cast.power, value: 9}
            """;
    private static final String RECALL = """
            id: recall
            target: self
            cost: {mana: 1}
            release:
              - command: {group: swords, verb: recall}
            """;
    private Skill compile(String text) { return new SkillCompiler().compile("test.yml", text); }
    private SkillSimulation world() {
        return new SkillSimulation(Map.of("mana", new ResourceDefinition(20, 20, 0)),
                new CombatLimits(10, 10, 10, 12, 12));
    }

    @Test void deterministicCrossCastRecall() {
        var trace = scenario();
        var other = scenario();
        long id = trace.getFirst().castId();
        assertTrue(id > 0);
        assertNotEquals(id, other.getFirst().castId());
        assertTrue(other.stream().allMatch(e -> e.castId() == other.getFirst().castId()));
        assertEquals(trace, other.stream().map(e -> new ObjectEvent(e.tick(), e.objectId(), e.owner(),
                e.group(), e.kind(), e.state(), e.verb(), id)).toList());
        assertEquals(36, trace.size());
        for (int i = 0; i < 12; i++) {
            assertEquals(ObjectEvent.Kind.SPAWNED, trace.get(i).kind());
            assertEquals(ObjectEvent.Kind.STATE_CHANGED, trace.get(i + 12).kind());
            assertEquals(ObjectEvent.Kind.EXPIRED, trace.get(i + 24).kind());
            assertEquals(trace.get(i).objectId(), trace.get(i + 24).objectId());
        }
    }

    private List<ObjectEvent> scenario() {
        try (var sim = world()) {
            var engine = sim.engine();
            var a = sim.spawn("team", 100, 0, 0, 0);
            var b = sim.spawn("team", 100, 1, 0, 0);
            var recall = compile(RECALL);
            assertEquals(NO_OBJECT, engine.cast(a, null, recall));
            assertEquals(ACCEPTED, engine.cast(a, null, compile(SUMMON)));
            assertEquals(0, engine.activeCasts());
            assertEquals(12, engine.activeObjects());
            assertEquals(NO_OBJECT, engine.cast(b, null, recall));
            assertEquals(CAPACITY, engine.cast(b, null, compile(SUMMON)));
            assertEquals(20, engine.balance(b, "mana"));
            sim.advance(1);
            assertEquals(ACCEPTED, engine.cast(a, null, recall));
            assertEquals(NO_OBJECT, engine.cast(a, null, recall));
            assertEquals(17, engine.balance(a, "mana"));
            for (var sword : engine.objects(a, "swords")) {
                assertEquals("returning", sword.state());
                assertEquals(3d, sword.values().get("power"));
            }
            sim.advance(4);
            assertEquals(0, engine.activeObjects());
            assertTrue(sim.errors().isEmpty());
            return sim.objectEvents();
        }
    }

    @Test void expiryDuringWindupAbortsBeforePaymentAndDetachTerminatesAll() {
        try (var sim = world()) {
            var a = sim.spawn("team", 100, 0, 0, 0);
            var engine = sim.engine();
            assertEquals(ACCEPTED, engine.cast(a, null, compile(SUMMON)));
            assertEquals(ACCEPTED, engine.cast(a, null, compile("cast: {duration: 5t}\ncooldown: 20t\n" + RECALL)));
            sim.advance(5);
            assertEquals(18, engine.balance(a, "mana"));
            assertEquals(0, engine.cooldownRemaining(a, "recall"));
            assertEquals(ACCEPTED, engine.cast(a, null, compile(SUMMON)));
            engine.detach(a);
            assertEquals(0, engine.activeObjects());
            assertEquals(12, sim.objectEvents().stream().filter(e -> e.kind() == ObjectEvent.Kind.DISSOLVED).count());
        }
    }

    @Test void insufficientBudgetRejectsWholeCommandWithoutPaymentUntilNextTick() {
        try (var sim = new SkillSimulation(Map.of("mana", new ResourceDefinition(20, 20, 0)),
                new CombatLimits(10, 10, 10, 24, 24, 12))) {
            var actor = sim.spawn("team", 100, 0, 0, 0);
            var engine = sim.engine();
            assertEquals(ACCEPTED, engine.cast(actor, null, compile(SUMMON)));
            assertEquals(CAPACITY, engine.cast(actor, null, compile(RECALL)));
            assertEquals(18, engine.balance(actor, "mana"));
            assertEquals(1, engine.capacityRejections());
            assertEquals(12, sim.objectEvents().size());
            sim.advance(1);
            assertEquals(ACCEPTED, engine.cast(actor, null, compile(RECALL)));
            assertEquals(24, sim.objectEvents().size());
        }
    }

    @Test void broaderCommandCannotChargeForAnOutOfRangeLaunch() {
        try (var sim = world()) {
            var a = sim.spawn("blue", 100, 0, 0, 0);
            var b = sim.spawn("red", 100, 10, 0, 0);
            var engine = sim.engine();
            var moving = compile(SUMMON.replace("initial: hover, verbs: {recall: returning}",
                    "initial: orbit, verbs: {attack: seek}, motion: {radius: 2, height: 1, spin: 2, speed: 1, range: 5, collision: 0.1, damage: 1, stagger: 1}"));
            var attack = compile(RECALL.replace("target: self", "target: {range: 16}").replace("verb: recall", "verb: attack"));
            assertEquals(ACCEPTED, engine.cast(a, null, moving));
            assertEquals(INVALID_TARGET, engine.cast(a, b, attack));
            assertEquals(18, engine.balance(a, "mana"));
            assertTrue(engine.objects(a, "swords").stream().allMatch(o -> o.state().equals("orbit")));
            sim.move(b, 4, 0, 0);
            assertEquals(ACCEPTED, engine.cast(a, b, attack));
        }
    }

    @Test void movingBudgetRejectsBeforePaymentAndLeavesPlainObjectsAvailable() {
        try (var sim = new SkillSimulation(Map.of("mana", new ResourceDefinition(20, 20, 0)),
                new CombatLimits(10, 10, 10, 30, 30, 100, 11))) {
            var actor = sim.spawn("team", 100, 0, 0, 0);
            var engine = sim.engine();
            var moving = compile(SUMMON.replace("initial: hover, verbs: {recall: returning}",
                    "initial: orbit, verbs: {}, motion: {radius: 2, height: 1, spin: 2, speed: 1, range: 12, collision: 0.1, damage: 1, stagger: 1}"));
            assertEquals(CAPACITY, engine.cast(actor, null, moving));
            assertEquals(20, engine.balance(actor, "mana"));
            assertEquals(0, engine.activeObjects());
            assertEquals(ACCEPTED, engine.cast(actor, null, compile(SUMMON)));
            assertEquals(12, engine.activeObjects());
        }
    }

    @Test void noLateOrUnboundedGroupOperations() {
        assertThrows(IllegalArgumentException.class, () -> compile(SUMMON.replace("count: 12", "count: 65")));
        assertThrows(IllegalArgumentException.class, () -> compile(SUMMON.replace("var.cast", "var.object")));
        assertThrows(IllegalArgumentException.class, () -> compile(RECALL.replace("- command", "- delay: 1t\n  - command")));
        assertThrows(IllegalArgumentException.class, () -> compile(SUMMON + "  - command: {group: swords, verb: recall}\n"));
    }
}
