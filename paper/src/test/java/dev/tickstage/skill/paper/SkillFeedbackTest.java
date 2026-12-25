package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.CastResult;
import dev.tickstage.skill.core.Charge;
import dev.tickstage.skill.core.CombatWorld;
import dev.tickstage.skill.core.DamageRequest;
import dev.tickstage.skill.core.DamageResult;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.SkillEngine;
import dev.tickstage.skill.core.resource.ResourceDefinition;
import dev.tickstage.skill.core.resource.ResourcePool;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SkillFeedbackTest {
    private final UUID actor = UUID.randomUUID();
    private final UUID target = UUID.randomUUID();
    private final List<String> messages = new ArrayList<>();
    private int releases;
    private final CombatWorld world = new CombatWorld() {
        @Override public boolean active(UUID actor) { return true; }
        @Override public boolean canTarget(UUID caster, UUID from, UUID target, double range) { return true; }
        @Override public Optional<UUID> nearestEnemy(UUID caster, UUID from, double radius, Set<UUID> excluded) {
            return Optional.empty();
        }
        @Override public double attribute(UUID actor, String key) { return fail(); }
        @Override public DamageResult damage(DamageRequest request) { return fail(); }
        @Override public void fx(String id, UUID from, UUID target) { releases++; }
    };
    private final SkillEngine engine = new SkillEngine(world, new ResourcePool(Map.of(
            "mana", new ResourceDefinition(100, 100, 0))));
    private final Skill charged = new Skill("bolt", "蓄雷枪", 16, new Skill.Preparation(2, true, new Charge(4, 10, 2), null), 80,
                List.of(new Action.Fx("bolt")), Map.of("mana", 25d), Skill.Target.ENEMY, 0, 1);
    private final Skill instant = new Skill("arc", "闪电", 16, new Skill.Preparation(0, true, null, null), 3,
                List.of(new Action.Fx("arc")), java.util.Map.of(), Skill.Target.ENEMY, 0, 1);
    private final SkillFeedback feedback = new SkillFeedback(engine, Map.of("mana", "法力"), true, (id, text) -> {
        messages.add(plain(text));
        return true;
    });

    private static String plain(Component text) {
        StringBuilder value = new StringBuilder(text instanceof TextComponent t ? t.content() : "");
        for (var child : text.children()) value.append(plain(child));
        return value.toString();
    }

    @Test void linkSnapshotUsesStableDeadlinesAndRealResourceAvailability() {
        assertEquals(CastResult.ACCEPTED, engine.cast(actor, target, instant));
        var slot = SkillLoadout.describe(engine, actor, instant);
        assertFalse(slot.available());
        assertEquals(3, slot.remaining(engine.currentTick()));
        engine.tick();
        assertEquals(slot, SkillLoadout.describe(engine, actor, instant));
        assertEquals(2, slot.remaining(engine.currentTick()));
        engine.tick();
        engine.tick();
        assertTrue(SkillLoadout.describe(engine, actor, instant).available());
        var costly = new Skill("costly", "昂贵", 16, instant.preparation(), 3, instant.release(),
                Map.of("mana", 120d), Skill.Target.ENEMY, 0, 1);
        var unavailable = SkillLoadout.describe(engine, actor, costly);
        assertFalse(unavailable.available());
        assertEquals("120 mana", unavailable.hint());
        assertEquals(100, engine.balance(actor, "mana"));
    }

    @Test void freeSkillsDoNotAdvertiseUnrelatedResources() {
        assertTrue(feedback.show(actor, instant, CastResult.ACCEPTED));
        assertFalse(messages.getLast().contains("法力"));
    }

    @Test void multipleCostsUseStableKeyOrderWithNoReservedResource() {
        var pool = new ResourcePool(Map.of("mana", new ResourceDefinition(100, 100, 0),
                "focus", new ResourceDefinition(10, 10, 0)));
        try (var game = new SkillEngine(world, pool)) {
            var hud = new SkillFeedback(game, Map.of("mana", "法力", "focus", "专注"), true,
                    (id, text) -> messages.add(plain(text)));
            var mixed = new Skill("mixed", "跃迁", 8, new Skill.Preparation(0, true, null, null), 0,
                List.of(new Action.Fx("rush")), Map.of("mana", 30d, "focus", 2d), Skill.Target.ENEMY, 0, 1);
            assertTrue(hud.show(actor, mixed, game.cast(actor, target, mixed)));
            assertEquals("跃迁  就绪  专注 8", messages.getLast());
        }
    }

    private void advance(int ticks) {
        for (int i = 0; i < ticks; i++) {
            engine.tick();
            feedback.tick();
        }
    }

    @AfterEach void close() {
        feedback.close();
        engine.close();
    }

    @Test void windupChargeThresholdManualReleaseAndBriefCooldownUseLiveEngineState() {
        feedback.show(actor, charged, engine.cast(actor, target, charged));
        assertEquals("蓄雷枪  准备中  法力 100", messages.getLast());
        advance(2);
        assertTrue(messages.getLast().contains("蓄力 □□□□□□□□□□ 0.2 秒后可释放"));
        advance(1);
        assertEquals(2, messages.size());
        advance(3);
        assertTrue(messages.getLast().contains("■■■■□□□□□□ 可释放"));
        assertEquals(0, releases);
        assertEquals(CastResult.ACCEPTED, engine.release(actor));
        advance(2);
        assertEquals("蓄雷枪  冷却 3.9 秒  法力 75", messages.getLast());
        advance(20);
        assertEquals(0, feedback.size());
        assertTrue(engine.cooldownRemaining(actor, charged.id()) > 0);
        int count = messages.size();
        advance(100);
        assertEquals(count, messages.size());
        assertEquals(1, releases);
        assertEquals(75, engine.balance(actor, "mana"));
    }

    @Test void aPassiveGrantShowsHeatAlongsideAFreeSkillCooldownAndOnItsOwn() {
        String heat = "emberblade:heat";
        var pool = new ResourcePool(Map.of(heat, new ResourceDefinition(100, 0, 0, "热量")));
        try (var game = new SkillEngine(world, pool)) {
            var hud = new SkillFeedback(game, Map.of(heat, "热量"), true, (id, text) -> messages.add(plain(text)));
            var rush = new Skill("rush", "踏火", 8, new Skill.Preparation(0, true, null, null), 40,
                List.of(new Action.Fx("rush")), java.util.Map.of(), Skill.Target.ENEMY, 0, 1);
            var kindle = SkillFixture.enemy("kindle", "余烬", 8, List.of(new Action.Resource(heat, 10, true)));
            assertTrue(hud.show(actor, rush, game.cast(actor, target, rush)));
            for (int i = 0; i < 12; i++) game.tick();
            assertEquals(CastResult.ACCEPTED, game.cast(actor, target, kindle));
            hud.passive(actor, kindle);
            assertEquals("踏火  冷却 1.4 秒  热量 10", messages.getLast());
            hud.forget(actor);
            assertEquals(CastResult.ACCEPTED, game.cast(actor, target, kindle));
            hud.passive(actor, kindle);
            assertEquals("余烬  热量 20", messages.getLast());
            assertEquals(0, hud.size());
            var flare = new Skill("flare", "焚天", 8, new Skill.Preparation(0, true, null, null), 80,
                List.of(new Action.Fx("flare")), Map.of(heat, 30d), Skill.Target.ENEMY, 0, 1);
            assertTrue(hud.show(actor, flare, game.cast(actor, target, flare)));
            assertEquals("焚天  资源不足  热量 20", messages.getLast());
        }
    }

    @Test void nestedCasterRewardsAreVisibleWithoutShowingResourcesGrantedToTheTarget() {
        var reward = new Action.Resource("emberblade:heat", 10, true);
        var other = new Action.Resource("focus", 5, false);
        var hit = new Action.Damage(dev.tickstage.skill.core.Formula.compile("1"), "magic", 0, List.of(reward, other));
        var skill = new Skill("cleave", "回锋", 8, new Skill.Preparation(0, true, null, null), 10,
                List.of(hit), java.util.Map.of(), Skill.Target.ENEMY, 0, 1);
        assertEquals(Set.of("emberblade:heat"), skill.casterResources());
    }

    @Test void automaticReleaseAndCooldownRejectionNeverRecast() {
        feedback.show(actor, charged, engine.cast(actor, target, charged));
        advance(12);
        assertEquals("蓄雷枪  冷却 4.0 秒  法力 75", messages.getLast());
        advance(30);
        feedback.show(actor, charged, engine.cast(actor, target, charged));
        assertEquals("蓄雷枪  冷却 2.5 秒  法力 75", messages.getLast());
        assertEquals(1, releases);
        assertEquals(75, engine.balance(actor, "mana"));
    }

    @Test void unregisteredManaIsNotReadAndShortCooldownRoundsUp() {
        try (var empty = new SkillEngine(world)) {
            var hud = new SkillFeedback(empty, Map.of(), true, (id, text) -> messages.add(plain(text)));
            assertTrue(hud.show(actor, instant, empty.cast(actor, target, instant)));
            assertEquals("闪电  冷却 0.2 秒", messages.getLast());
            for (int i = 0; i < 4; i++) {
                empty.tick();
                hud.tick();
            }
            assertEquals(List.of("闪电  冷却 0.2 秒", "闪电  冷却 0.1 秒", "闪电  就绪"), messages);
            assertEquals(0, hud.size());
        }
    }

    @Test void interruptedPreparationIsNotMisreportedAsAnActiveCharge() {
        feedback.show(actor, charged, engine.cast(actor, target, charged));
        advance(4);
        assertTrue(engine.interrupt(actor));
        advance(2);
        assertEquals(0, feedback.size());
        assertFalse(messages.getLast().contains("可释放"));
        assertEquals(0, releases);
    }

    @Test void optOutForgetAndCloseStopUpdatesWithoutClearingSomeoneElsesBar() {
        var disabled = new SkillFeedback(engine, Map.of("mana", "法力"), false, (id, text) -> fail());
        assertFalse(disabled.show(actor, charged, CastResult.ACCEPTED));
        assertEquals(0, disabled.size());
        assertFalse(feedback.show(actor, charged, CastResult.INVALID_TARGET));
        assertTrue(messages.isEmpty());
        assertTrue(feedback.show(actor, charged, CastResult.INSUFFICIENT_RESOURCE));
        assertEquals(List.of("蓄雷枪  资源不足  法力 100"), messages);
        feedback.show(actor, charged, engine.cast(actor, target, charged));
        feedback.forget(actor);
        advance(4);
        assertEquals(2, messages.size());
        feedback.close();
        feedback.show(actor, charged, CastResult.ACCEPTED);
        advance(20);
        assertEquals(2, messages.size());
        assertEquals(1, releases);
    }

    @Test void boundedViewerCacheEvictsOldestAndDropsOfflineViewers() {
        var offline = new SkillFeedback(engine, Map.of("mana", "法力"), true, (id, text) -> false);
        assertFalse(offline.show(actor, instant, engine.cast(actor, target, instant)));
        assertEquals(0, offline.size());
        for (int i = 0; i < 520; i++) {
            var id = UUID.randomUUID();
            feedback.show(id, instant, engine.cast(id, target, instant));
        }
        assertEquals(512, feedback.size());
        advance(4);
        assertEquals(0, feedback.size());
    }

    @Test void interruptReplacesAStaleChargeBarOnlyOnce() {
        assertTrue(feedback.show(actor, charged, engine.cast(actor, target, charged)));
        advance(4);
        assertTrue(engine.interrupt(actor));
        assertTrue(feedback.interrupted(actor));
        assertFalse(feedback.interrupted(actor));
        advance(20);
        assertEquals("蓄雷枪  已打断", messages.getLast());
        assertEquals(0, releases);
        assertEquals(100, engine.balance(actor, "mana"));
    }

    @Test void unavailableManaDoesNotHideTheCooldownPrompt() {
        try (var unavailable = new SkillEngine(world)) {
            var hud = new SkillFeedback(unavailable, Map.of("mana", "法力"), true, (id, text) -> messages.add(plain(text)));
            var usesMana = new Skill("arc", "闪电", 16, new Skill.Preparation(0, true, null, null), 3,
                List.of(new Action.Fx("arc")), Map.of("mana", 1d), Skill.Target.ENEMY, 0, 1);
            assertTrue(hud.show(actor, usesMana, unavailable.cast(actor, target, instant)));
            assertEquals("闪电  冷却 0.2 秒  法力未知", messages.getLast());
        }
    }

    @Test void deliveryFailureCannotPreventReleaseOrChargeTwice() {
        var broken = new SkillFeedback(engine, Map.of("mana", "法力"), true, (id, text) -> {
            throw new IllegalStateException("test delivery failure");
        });
        assertFalse(broken.show(actor, charged, engine.cast(actor, target, charged)));
        assertEquals(0, broken.size());
        advance(20);
        assertEquals(1, releases);
        assertEquals(75, engine.balance(actor, "mana"));
    }
}
