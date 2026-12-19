package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.*;
import dev.tickstage.skill.core.combat.Attributes;
import dev.tickstage.skill.core.combat.DamagePipeline;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class CastDamageLedgerTest {
    private final DamageWatch watch = new DamageWatch();
    private final UUID actor = UUID.randomUUID(), target = UUID.randomUUID();
    private final Skill skill = new Skill("strike", "Strike", 8, 0, true, 0,
            List.of(new Action.Damage(Formula.compile("4"), "physical")));
    private final SkillEngine engine = new SkillEngine(new CombatWorld() {
        public boolean active(UUID id) { return true; }
        public boolean canTarget(UUID a, UUID b, UUID c, double d) { return true; }
        public Optional<UUID> nearestEnemy(UUID a, UUID b, double d, Set<UUID> excluded) { return Optional.empty(); }
        public double attribute(UUID id, String key) { return fail(); }
        public void fx(String id, UUID from, UUID to) {}
        public DamagePipeline damagePipeline(Attributes attributes) {
            return new DamagePipeline(request -> request.amount() / 2, this::damage, watch);
        }
        public DamageResult damage(DamageRequest request) {
            var result = new DamageResult(DamageResult.Outcome.APPLIED, 1);
            watch.delegated(request, result);
            return result;
        }
    });
    private boolean primary = true;
    private final PaperSkillService api = new PaperSkillService(engine, () -> Map.of("strike", skill), () -> primary,
            new CastMetrics(engine, 8), watch);

    @AfterEach void close() { engine.close(); }
    private CastHandle cast() { return api.castTracked(actor, target, "strike", 1).handle(); }
    private void later(CastHandle handle, int object) {
        watch.completed(new DamageRequest(actor, target, "strike", 4, "physical", handle.id(), object),
                2, DamageResult.unknown());
    }

    @Test void instantAndLaterDamageStayWithTheCorrectAdmissionAndSurviveWatchChanges() {
        var a = cast();
        var snapshot = api.damageHistory(a);
        assertFalse(snapshot.expired());
        assertEquals(1, snapshot.total());
        var entry = snapshot.entries().getFirst();
        assertEquals(a.id(), entry.request().castId());
        assertEquals(4, entry.request().amount());
        assertEquals(2, entry.submitted());
        assertEquals(1, entry.result().healthLost());
        assertEquals("外部服务回执", entry.detail());
        assertThrows(UnsupportedOperationException.class, () -> snapshot.entries().clear());
        watch.start(actor);
        var b = cast();
        watch.clear();
        later(a, 91);
        assertFalse(api.clearCast(a));
        assertEquals(1, snapshot.total());
        assertEquals(1, api.damageHistory(b).total());
        assertEquals(2, api.damageHistory(a).total());
        var last = api.damageHistory(a).entries().getLast();
        assertEquals(91, last.request().objectId());
        assertTrue(Double.isNaN(last.result().healthLost()));
        assertEquals("", last.detail());
    }

    @Test void latestEntriesAreBoundedAndEvictionIsFinal() {
        var h = cast();
        for (int i = 1; i <= 65; i++) later(h, i);
        var snapshot = api.damageHistory(h);
        assertEquals(66, snapshot.total());
        assertTrue(snapshot.truncated());
        assertEquals(64, snapshot.entries().size());
        assertEquals(2, snapshot.entries().getFirst().request().objectId());
        for (int i = 0; i < 512; i++) cast();
        later(h, 66);
        assertTrue(api.damageHistory(h).expired());
        assertTrue(api.damageHistory(h).entries().isEmpty());
    }

    @Test void readsDoNotRenewButDamageDoes() {
        var a = cast();
        var b = cast();
        for (int i = 0; i < 1199; i++) watch.tick();
        assertFalse(api.damageHistory(a).expired());
        later(b, 1);
        watch.tick();
        assertTrue(api.damageHistory(a).expired());
        assertFalse(api.damageHistory(b).expired());
    }

    @Test void foreignAndClosedOrOffThreadQueriesFollowStatusContract() {
        var h = cast();
        var other = new CastDamageLedgerTest();
        try { assertNull(api.damageHistory(other.cast())); }
        finally { other.close(); }
        primary = false;
        assertThrows(IllegalStateException.class, () -> api.damageHistory(h));
        primary = true;
        api.close();
        assertThrows(IllegalStateException.class, () -> api.damageHistory(h));
    }
}
