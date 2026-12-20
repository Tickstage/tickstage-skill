package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.Charge;
import dev.tickstage.skill.core.CombatWorld;
import dev.tickstage.skill.core.DamageRequest;
import dev.tickstage.skill.core.DamageResult;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.SkillEngine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static dev.tickstage.skill.core.CastResult.*;
import static org.junit.jupiter.api.Assertions.*;

class CastMetricsTest {
    private int releases;
    private final UUID actor = UUID.randomUUID();
    private final Skill skill = new Skill("arc", "Arc", 8, new Skill.Preparation(0, true, new Charge(1, 2, 1), null), 3,
                List.of(new Action.Fx("spark")), Map.of(), Skill.Target.SELF, 0, 1);
    private final CombatWorld world = new CombatWorld() {
        @Override public boolean active(UUID actor) { return true; }
        @Override public boolean canTarget(UUID caster, UUID from, UUID target, double range) { return fail(); }
        @Override public Optional<UUID> nearestEnemy(UUID caster, UUID from, double radius, Set<UUID> excluded) {
            return fail();
        }
        @Override public double attribute(UUID actor, String key) { return fail(); }
        @Override public DamageResult damage(DamageRequest request) { return fail(); }
        @Override public void fx(String id, UUID from, UUID to) { releases++; }
    };
    private final SkillEngine engine = new SkillEngine(world);
    private final CastMetrics metrics = new CastMetrics(engine, 3);

    @AfterEach void close() { engine.close(); }

    @Test void countsEachEntryOnceAndBoundsOnlyTheSampleWindow() {
        assertEquals(0, metrics.snapshot().count());
        assertEquals(ACCEPTED, metrics.cast(actor, null, skill, 1));
        assertEquals(TOO_EARLY, metrics.release(actor));
        assertEquals(0, releases);
        engine.tick();
        assertEquals(ACCEPTED, metrics.release(actor));
        assertEquals(COOLDOWN, metrics.cast(actor, null, skill, 1));
        assertEquals(NOT_CHARGING, metrics.release(actor));
        assertEquals(1, releases);
        assertEquals(5, metrics.attempts());
        assertEquals(2, metrics.accepted());
        assertEquals(3, metrics.snapshot().count());
        assertEquals("施法受理 1 / 2  未受理 COOLDOWN=1", metrics.castSummary());
        assertEquals("手动释放受理 1 / 3  未受理 NOT_CHARGING=1  TOO_EARLY=1", metrics.releaseSummary());
    }

    @Test void exceptionsPropagateAndAutomaticReleaseIsNotAnotherManualEntry() {
        assertThrows(IllegalArgumentException.class, () -> metrics.cast(actor, null, skill, 0));
        assertEquals(1, metrics.attempts());
        assertEquals(0, metrics.accepted());
        assertEquals(1, metrics.snapshot().count());
        assertEquals(ACCEPTED, metrics.cast(actor, null, skill, 1));
        engine.tick();
        engine.tick();
        assertEquals(1, releases);
        assertEquals(2, metrics.attempts());
        assertEquals(1, metrics.accepted());
        assertEquals(2, metrics.snapshot().count());
        assertEquals("施法受理 1 / 2  未受理 异常=1", metrics.castSummary());
        assertEquals("手动释放受理 0 / 0", metrics.releaseSummary());
    }

    @Test void rejectsEmptyWindowsAndMismatchedEnginesBeforeUse() {
        assertThrows(IllegalArgumentException.class, () -> new CastMetrics(engine, 0));
        try (var other = new SkillEngine(world)) {
            assertThrows(IllegalArgumentException.class, () -> new PaperSkillService(other, Map::of, () -> true, metrics));
        }
        assertEquals(0, metrics.attempts());
    }
}
