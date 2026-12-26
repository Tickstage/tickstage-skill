package dev.tickstage.skill.core.combat;

import dev.tickstage.skill.core.DamageRequest;
import dev.tickstage.skill.core.DamageResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class DamagePipelineTest {
    private final UUID caster = UUID.randomUUID();
    private final UUID target = UUID.randomUUID();
    private final DamageRequest hit = new DamageRequest(caster, target, "strike", 100, "physical");
    private final Attributes attributes = new Attributes((id, key) -> DamagePipeline.DEFAULTS.get(key));
    private final List<DamageRequest> commits = new ArrayList<>();

    private DamageResult commit(DamageRequest request) {
        commits.add(request);
        return DamageResult.unknown();
    }

    @Test void defaultPassesThroughOriginalRequestAndOutcomeExactlyOnce() {
        for (var result : List.of(DamageResult.unknown(), new DamageResult(DamageResult.Outcome.CANCELLED, 0),
                new DamageResult(DamageResult.Outcome.IMMUNE, 0), new DamageResult(DamageResult.Outcome.APPLIED, 2))) {
            commits.clear();
            var pipeline = new DamagePipeline(request -> {
                assertSame(hit, request);
                commits.add(request);
                return result;
            });
            assertSame(result, pipeline.apply(hit));
            assertEquals(List.of(hit), commits);
        }
    }

    @Test void reportsOriginalAndSubmittedAmountsOnceWithoutChangingTheOutcomeOrRetrying() {
        var sent = new ArrayList<Double>();
        var outcomes = new ArrayList<DamageResult.Outcome>();
        DamagePipeline.Observer observer = (original, submitted, result) -> {
            assertSame(hit, original);
            sent.add(submitted);
            outcomes.add(result.outcome());
            throw new IllegalStateException("diagnostics unavailable");
        };
        var result = new DamageResult(DamageResult.Outcome.APPLIED, 7);
        var pipeline = new DamagePipeline(r -> 40, r -> { commits.add(r); return result; }, observer);
        assertSame(result, pipeline.apply(hit));
        pipeline.apply(hit, () -> false);
        new DamagePipeline(r -> 0, this::commit, observer).apply(hit);
        assertEquals(List.of(40d, 0d, 0d), sent);
        assertEquals(List.of(DamageResult.Outcome.APPLIED, DamageResult.Outcome.CANCELLED, DamageResult.Outcome.IMMUNE), outcomes);
        assertEquals(1, commits.size());
        assertEquals(40, commits.getFirst().amount());
    }

    @Test void thirdPartyResolverChangesOnlyAmountAndBackendFailureDoesNotRetry() {
        var failure = new IllegalStateException("failed after applying damage");
        var pipeline = new DamagePipeline(request -> 42, request -> {
            commits.add(request);
            throw failure;
        });
        assertSame(failure, assertThrows(IllegalStateException.class, () -> pipeline.apply(hit)));
        assertEquals(List.of(new DamageRequest(caster, target, "strike", 42, "physical")), commits);
    }

    @Test void immunityAndInvalidResolutionsNeverReachBackend() {
        assertEquals(new DamageResult(DamageResult.Outcome.IMMUNE, 0),
                new DamagePipeline(request -> 0, this::commit).apply(hit));
        for (double invalid : new double[]{-1, Double.NaN, Double.POSITIVE_INFINITY})
            assertThrows(IllegalArgumentException.class, () -> new DamagePipeline(r -> invalid, this::commit).apply(hit));
        assertTrue(commits.isEmpty());
    }

    @Test void defaultsAreNeutralAndForeignTypesNeedNoAttributes() {
        var defaults = DamagePipeline.builtin(attributes, () -> fail("unexpected roll"));
        assertEquals(100, defaults.resolve(hit));
        var failure = new IllegalArgumentException("unsupported key");
        var unsupported = new Attributes((id, key) -> { throw failure; });
        var pipeline = new DamagePipeline(DamagePipeline.builtin(unsupported, () -> 0), this::commit);
        assertSame(failure, assertThrows(IllegalArgumentException.class, () -> pipeline.apply(hit)));
        var custom = new DamageRequest(caster, target, "strike", 77, "custom");
        pipeline.apply(custom);
        assertEquals(List.of(custom), commits);
    }

    @Test void defensePenetrationCritAndReductionUseCorrectActorsAndDamageTypes() {
        attributes.replace(target, "armor", List.of(new Modifier("physical_defense", 120, 1),
                new Modifier("magic_defense", 350, 1), new Modifier("damage_reduction", .25, 1)));
        attributes.replace(caster, "gear", List.of(new Modifier("physical_penetration", 20, 1),
                new Modifier("magic_penetration", 50, 1), new Modifier("crit_chance", .3, 1),
                new Modifier("crit_multiplier", .5, 1), new Modifier("damage_multiplier", 0, 2)));
        var crit = DamagePipeline.builtin(attributes, () -> .299);
        var ordinary = DamagePipeline.builtin(attributes, () -> .3);
        new DamagePipeline(crit, this::commit).apply(hit);
        new DamagePipeline(ordinary, this::commit).apply(hit);
        assertTrue(commits.get(0).critical());
        assertFalse(commits.get(1).critical());
        assertEquals(150, crit.resolve(hit));
        assertEquals(75, ordinary.resolve(hit));
        var magic = new DamageRequest(caster, target, "strike", 100, "magic");
        assertEquals(75, crit.resolve(magic));
        assertEquals(37.5, ordinary.resolve(magic));
    }

    @Test void clampsChancesMitigationAndExcessPenetration() {
        attributes.replace(target, "gear", List.of(new Modifier("physical_defense", 5, 1)));
        attributes.replace(caster, "gear", List.of(new Modifier("physical_penetration", 50, 1),
                new Modifier("crit_chance", 2, 1)));
        var resolver = DamagePipeline.builtin(attributes, () -> fail("unexpected roll"));
        assertEquals(150, resolver.resolve(hit));
        attributes.replace(target, "shield", List.of(new Modifier("damage_reduction", 1.5, 1)));
        assertEquals(0, resolver.resolve(hit));
        attributes.replace(target, "shield", List.of(new Modifier("damage_reduction", -1, 1)));
        attributes.replace(caster, "curse", List.of(new Modifier("crit_chance", -3, 1)));
        assertEquals(100, resolver.resolve(hit));
    }

    @Test void invalidRandomSampleAbortsBeforeCommit() {
        attributes.replace(caster, "s", List.of(new Modifier("crit_chance", .5, 1)));
        var pipeline = new DamagePipeline(DamagePipeline.builtin(attributes, () -> Double.NaN), this::commit);
        assertThrows(IllegalArgumentException.class, () -> pipeline.apply(hit));
        assertTrue(commits.isEmpty());
    }
}
