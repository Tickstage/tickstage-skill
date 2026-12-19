package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.object.ObjectSnapshot;
import dev.tickstage.skill.core.projectile.Aabb;
import dev.tickstage.skill.core.projectile.Vec3;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static dev.tickstage.skill.core.CastResult.ACCEPTED;
import static org.junit.jupiter.api.Assertions.*;

class ObjectVariableTest {
    private static final String SOURCE = """
            id: demo:launch
            target: self
            release:
              - spawn:
                  group: demo:orbs
                  count: 2
                  lifetime: 120t
                  initial: orbit
                  verbs: {strike: seek}
                  motion: {radius: 1, height: 0, spin: 0, speed: 1, range: 20, collision: 0.2, damage: 3, stagger: 0}
                  onDamage:
            """;
    private static final String COUNT = """
            - add: {key: var.object.hits, value: 1}
            - if: "var.object.hits >= 2"
              then:
                - heal: "var.object.hits * 2"
                - set: {key: var.object.hits, value: 0}
              else:
                - set: {key: var.object.first, value: var.object.hits}
            """;
    private final SkillCompiler parser = new SkillCompiler();
    private final Skill strike = parser.compile("command", """
            id: strike
            target: {range: 20}
            release: [{command: {group: 'demo:orbs', verb: strike}}]
            """);

    private Skill compile(String actions) {
        return parser.compile("counter", SOURCE + actions.indent(8));
    }

    @Test void eachInstanceOwnsItsThresholdAndResetAcrossVolleys() {
        try (var sim = new SkillSimulation()) {
            var engine = sim.engine();
            var actor = sim.spawn("a", 100, 0, 0, 0);
            var target = sim.spawn("b", 100, 7, 0, 0);
            var spawn = compile(COUNT);
            assertEquals(ACCEPTED, engine.cast(actor, null, spawn));
            assertEquals(ACCEPTED, engine.cast(actor, target, strike));
            sim.advance(24);
            var first = engine.objects(actor, "demo:orbs");
            assertEquals(2, first.size());
            var one = Map.of("first", 1d, "hits", 1d);
            assertEquals(List.of(one, one), first.stream().map(ObjectSnapshot::objectValues).toList());
            assertTrue(sim.heals().isEmpty());

            // A later summon shares the group and owner but starts with empty object state.
            assertEquals(ACCEPTED, engine.cast(actor, null, spawn));
            assertEquals(ACCEPTED, engine.cast(actor, target, strike));
            sim.advance(24);
            var reset = Map.of("first", 1d);
            assertEquals(List.of(reset, reset, one, one),
                    engine.objects(actor, "demo:orbs").stream().map(ObjectSnapshot::objectValues).toList());
            assertEquals(one, first.getFirst().objectValues());
            assertEquals(List.of(4d, 4d), sim.heals().stream().map(SkillSimulation.Heal::requested).toList());
            assertEquals(6, sim.hits().size());
            assertTrue(sim.errors().isEmpty(), sim.errors()::toString);
            sim.advance(100);
            assertTrue(engine.objects(actor, "demo:orbs").isEmpty());
            assertEquals(ACCEPTED, engine.cast(actor, null, spawn));
            assertTrue(engine.objects(actor, "demo:orbs").stream().allMatch(p -> p.objectValues().isEmpty()));
        }
    }

    @Test void blockedObjectsDoNotCountAndOwnerReadsAreStillTracked() {
        var spawn = compile(COUNT.replace("value: 1}", "value: '1 + var.owner.bonus'}"));
        assertTrue(spawn.usesOwnerVariables());
        try (var sim = new SkillSimulation()) {
            var engine = sim.engine();
            var actor = sim.spawn("a", 100, 0, 0, 0);
            var target = sim.spawn("b", 100, 7, 0, 0);
            assertEquals(ACCEPTED, engine.cast(actor, null, spawn));
            assertEquals(ACCEPTED, engine.cast(actor, target, strike));
            sim.projectileWorld().addObstacle(new Aabb(new Vec3(4, -3, -3), new Vec3(5, 3, 3)));
            sim.advance(24);
            assertTrue(sim.hits().isEmpty());
            assertTrue(engine.objects(actor, "demo:orbs").stream().allMatch(p -> p.objectValues().isEmpty()));
            assertTrue(sim.errors().isEmpty());
        }
    }

    @Test void lethalHitUpdatesOnlyLocalStateAndSkipsBothSidesOfVictimConditions() {
        var skill = parser.compile("fatal", SOURCE.replace("count: 2", "count: 1") + """
                - add: {key: var.object.hits, value: 1}
                - if: "target.health > 0"
                  then: [{set: {key: var.object.bad, value: 1}}]
                  else: [{set: {key: var.object.bad, value: 2}}]
                - set: {key: var.object.live, value: target.health}
                - if: "var.object.hits == 1"
                  then:
                    - heal: 5
                    - set: {key: var.object.combo, value: "var.object.hits + 1"}
                """.indent(8));
        try (var sim = new SkillSimulation()) {
            var engine = sim.engine();
            var actor = sim.spawn("a", 100, 0, 0, 0);
            var target = sim.spawn("b", 1, 7, 0, 0);
            assertEquals(ACCEPTED, engine.cast(actor, null, skill));
            assertEquals(ACCEPTED, engine.cast(actor, target, strike));
            sim.advance(24);
            assertEquals(0, sim.health(target));
            assertEquals(Map.of("hits", 1d, "combo", 2d),
                    engine.objects(actor, "demo:orbs").getFirst().objectValues());
            assertTrue(sim.heals().isEmpty());
            assertTrue(sim.errors().isEmpty(), sim.errors()::toString);
        }
    }

    @Test void rejectsForeignWritesRecursionAndBudgetBypass() {
        for (String key : List.of("var.cast.hits", "var.owner.hits")) {
            assertThrows(IllegalArgumentException.class, () -> compile("- add: {key: " + key + ", value: 1}"));
            assertThrows(IllegalArgumentException.class, () -> compile(COUNT.replace("var.object.first", key)));
        }
        assertThrows(IllegalArgumentException.class, () -> compile(COUNT.replace("heal:", "damage:")));
        String write = "{add: {key: var.object.hits, value: 1}}";
        var eight = String.join(",", Collections.nCopies(8, write));
        assertThrows(IllegalArgumentException.class,
                () -> compile("- if: 'var.object.hits > 0'\n  then: [" + eight + "]\n  else: [" + eight + "]"));
        var leak = SOURCE + COUNT.indent(8) + "  - heal: var.object.hits\n";
        assertThrows(IllegalArgumentException.class, () -> parser.compile("bad", leak));
        var scope = compile(COUNT).release().getFirst();
        var spawn = (dev.tickstage.skill.core.Action.Spawn) scope;
        var branch = spawn.spec().onDamage().getLast();
        assertThrows(IllegalArgumentException.class, () -> Skill.checkRelease(List.of(branch)));
    }
}
