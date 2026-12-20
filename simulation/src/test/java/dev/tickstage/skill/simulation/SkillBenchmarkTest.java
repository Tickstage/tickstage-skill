package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.ActionCatalog;
import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.Formula;
import dev.tickstage.skill.core.Skill;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.*;

class SkillBenchmarkTest {
    private static SkillBenchmark.Scenario scenario(String skill) throws IOException, URISyntaxException {
        var root = Path.of(SkillBenchmarkTest.class.getResource("/resources.yml").toURI()).getParent();
        return SkillBenchmark.load(root.resolve("skills"), root.resolve("statuses"), root.resolve("resources.yml"), skill);
    }

    @Test void extensionBenchmarksRequireMatchingServicesAndCountRealCallbacksOnly() throws Exception {
        var action = new Action.Extension("demo:mark", Map.of("power", Formula.compileSkill("caster.attack"),
                "level", Formula.compileSkill("skill.level")), Map.of());
        var skill = new Skill("demo", "Demo", 8, new Skill.Preparation(0, true, null, null), 0,
                List.of(new Action.Repeat(3, 1, List.of(action))), java.util.Map.of(), Skill.Target.ENEMY, 0, 1);
        var scenario = new SkillBenchmark.Scenario(List.of(skill), Map.of());
        assertThrows(IllegalArgumentException.class, () -> SkillBenchmark.run(scenario, 1, true));
        assertThrows(IllegalArgumentException.class,
                () -> SkillBenchmark.run(scenario, 1, true, new ActionCatalog(List.of())));
        var catalog = ActionCatalog.parse("actions", new ActionCatalog(List.of(action.signature())).json());
        var result = SkillBenchmark.run(scenario, 400, true, catalog);
        assertEquals(200, result.accepted());
        assertEquals(600, result.extensionCalls());
        assertEquals(1200, result.evaluatedArgs());
        assertEquals(0, result.errors());
        assertTrue(result.beforeClose().empty());
    }

    @Test void nearestRankWorksForSmallAndUnorderedInputs() {
        assertEquals(new SkillBenchmark.Timing(5, 5, 5, 5), SkillBenchmark.Timing.measure(new long[]{5}));
        var samples = LongStream.range(0, 100).map(i -> 100 - i).toArray();
        assertEquals(new SkillBenchmark.Timing(50, 95, 99, 100), SkillBenchmark.Timing.measure(samples));
    }

    @Test void healingScenariosUseInjuredAlliesAndCountHealthRestored() throws Exception {
        var direct = SkillBenchmark.run(scenario("healing_touch"), 400, true);
        assertEquals(200, direct.accepted());
        assertEquals(600, direct.heals());
        assertEquals(1600, direct.restored());
        assertEquals(0, direct.hits());
        var group = SkillBenchmark.run(scenario("healing_circle"), 100, true);
        assertEquals(100, group.accepted());
        assertTrue(group.heals() > group.accepted());
        assertTrue(group.restored() > 0);
        assertTrue(group.beforeClose().empty());
    }

    @Test void burstReportsSubmissionTicksSeparatelyAndCountsCompletedDashSteps() throws Exception {
        var dash = scenario("gale_step");
        var result = SkillBenchmark.run(dash, 401, true);
        assertEquals(3, result.submissionTicks());
        assertEquals(300, result.accepted());
        assertEquals(900, result.motionSteps());
        assertEquals(100 * (10 + 5 * .4375), result.distance(), 1e-8);
        assertTrue(result.submissionTiming().max() <= result.timing().max());
        assertEquals(100, result.beforeClose().motions());
        assertTrue(result.afterClose().empty());
        var staggered = SkillBenchmark.run(dash, 401, false);
        assertEquals(201, staggered.submissionTicks());
        assertEquals(201, staggered.accepted());
    }

    @Test void groundBenchmarkCountsOnlyTheThreePulseTicksAndClearsEveryField() throws Exception {
        var field = scenario("frost_circle");
        var before = SkillBenchmark.run(field, 25, true);
        assertEquals(100, before.beforeClose().zones());
        assertEquals(0, before.impactTicks());
        assertEquals(0, before.impactTiming().max());
        var result = SkillBenchmark.run(field, 200, true);
        assertEquals(1, result.submissionTicks());
        assertEquals(100, result.accepted());
        assertEquals(3, result.impactTicks());
        assertEquals(2400, result.hits());
        assertTrue(result.impactTiming().max() <= result.timing().max());
        assertTrue(result.beforeClose().empty());
        assertEquals(0, result.errors());
    }

    @Test void repeatedRunsResetTheWorldAndCleanPendingWork() throws Exception {
        var mix = scenario(null);
        var first = SkillBenchmark.run(mix, 400, false);
        var second = SkillBenchmark.run(mix, 400, false);
        assertEquals(200, first.attempts());
        assertEquals(first.attempts(), first.accepted());
        assertTrue(first.hits() > first.accepted());
        assertEquals(0, first.errors());
        assertFalse(first.beforeClose().empty());
        assertTrue(first.afterClose().empty());
        assertEquals(first.accepted(), second.accepted());
        assertEquals(first.hits(), second.hits());
        assertEquals(first.beforeClose(), second.beforeClose());
        assertTrue(second.afterClose().empty());
        assertEquals(0, second.errors());
    }

    @Test void burstCastsAllActorsAndSingleSkillSelectionUsesConfiguredData() throws Exception {
        var start = SkillBenchmark.run(scenario("storm_field"), 1, true);
        assertEquals(100, start.accepted());
        assertEquals(100, start.beforeClose().zones());
        assertTrue(start.afterClose().empty());
        var chain = SkillBenchmark.run(scenario("chain_lightning"), 100, true);
        assertEquals(100, chain.attempts());
        assertEquals(100, chain.accepted());
        assertEquals(400, chain.hits());
        assertTrue(chain.beforeClose().empty());
        assertTrue(chain.afterClose().empty());
        assertThrows(IllegalArgumentException.class, () -> scenario("missing"));
    }
}
