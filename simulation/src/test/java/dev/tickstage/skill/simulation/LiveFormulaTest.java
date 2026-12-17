package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.compiler.SkillValidation;
import dev.tickstage.skill.compiler.StatusCompiler;
import dev.tickstage.skill.core.resource.ResourceDefinition;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static dev.tickstage.skill.core.CastResult.ACCEPTED;
import static org.junit.jupiter.api.Assertions.*;

class LiveFormulaTest {
    private final Map<String, ResourceDefinition> pools = Map.of("mana", new ResourceDefinition(20, 20, 0));
    private final SkillCompiler compiler = new SkillCompiler(Map.of("fire:mark",
            new StatusCompiler().compile("mark", "id: fire:mark\nduration: 1s\nmaxStacks: 5")));
    private final SkillValidation checks = new SkillValidation(pools, key -> false, type -> true, fx -> true);

    @Test void readingStacksDistinguishesTheOwnerAndSeesEarlierActionsImmediately() {
        var mark = compiler.compile("mark", """
                id: mark
                release:
                  - status: {id: fire:mark, stacks: 2}
                  - if: "target.stacks(fire:mark) >= 3"
                    then:
                      - damage: "target.stacks(fire:mark) * 2"
                      - removeStatus: fire:mark
                """);
        checks.check("mark", mark);
        try (var sim = new SkillSimulation()) {
            var a = sim.spawn("blue", 20, 0, 0, 0);
            var b = sim.spawn("blue", 20, 1, 0, 0);
            var enemy = sim.spawn("red", 20, 2, 0, 0);
            var engine = sim.engine();
            assertEquals(ACCEPTED, engine.cast(a, enemy, mark));
            assertEquals(ACCEPTED, engine.cast(b, enemy, mark));
            assertEquals(20, sim.health(enemy));
            assertEquals(ACCEPTED, engine.cast(a, enemy, mark));
            assertEquals(12, sim.health(enemy));
            assertEquals(0, engine.stacks(a, enemy, "fire:mark"));
            assertEquals(2, engine.stacks(b, enemy, "fire:mark"));
            sim.advance(20);
            assertEquals(0, engine.activeStatuses());
            assertTrue(sim.errors().isEmpty());
        }
    }

    @Test void projectilesReadPostPaymentBalancesAtImpactWithoutCapturingMutableCasts() {
        var shot = compiler.compile("drain", """
                id: drain
                cost: {mana: 6}
                release:
                  - projectile:
                      range: 6
                      speed: 20
                      onHit:
                        - if: "target.resource(mana) > caster.resource(mana)"
                          then: [{damage: "target.resource(mana) - caster.resource(mana)"}]
                  - resource: {id: mana, add: 2, target: caster}
                """);
        checks.check("drain", shot);
        try (var sim = new SkillSimulation(pools)) {
            var a = sim.spawn("blue", 20, 0, 0, 0);
            var b = sim.spawn("red", 20, 4, 0, 0);
            assertEquals(ACCEPTED, sim.engine().cast(a, b, shot));
            assertEquals(16, sim.engine().balance(a, "mana"));
            assertEquals(0, sim.engine().activeCasts());
            sim.advance(5);
            assertEquals(16, sim.health(b));
            assertTrue(sim.errors().isEmpty());
        }
    }

    @Test void unknownIdsAreRejectedEvenInUnreachableBranches() {
        for (String tag : new String[]{"damage", "heal", "if"}) {
            String suffix = tag.equals("if") ? " > 0\n    then: [{heal: 1}]" : "";
            String prefix = "id: spark\nrelease:\n  - " + tag + ": ";
            var failure = assertThrows(IllegalArgumentException.class, () ->
                    compiler.compile("skill.yml", prefix + "caster.stacks(absent)" + suffix));
            assertTrue(failure.getMessage().contains("$.release[0]." + tag), failure::getMessage);
            var missing = compiler.compile("skill.yml", prefix + "caster.resource(absent)" + suffix);
            assertThrows(IllegalArgumentException.class, () -> checks.check("skill.yml", missing));
        }
        var nested = compiler.compile("skill.yml", """
                id: spark
                release:
                  - if: "false"
                    then: [{heal: "caster.resource(absent)"}]
                """);
        assertThrows(IllegalArgumentException.class, () -> checks.check("skill.yml", nested));
    }
}
