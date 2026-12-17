package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.CombatWorld;
import dev.tickstage.skill.core.DamageRequest;
import dev.tickstage.skill.core.DamageResult;
import dev.tickstage.skill.core.Formula;
import dev.tickstage.skill.core.geometry.GroundPoint;
import dev.tickstage.skill.core.projectile.Vec3;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.SkillEngine;
import dev.tickstage.skill.core.resource.ResourceDefinition;
import dev.tickstage.skill.core.resource.ResourcePool;
import dev.tickstage.skill.core.status.StatusDefinition;
import dev.tickstage.skill.paper.api.TickstageSkillApi;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static dev.tickstage.skill.paper.api.TickstageSkillApi.Result.*;
import static org.junit.jupiter.api.Assertions.*;

class PaperSkillServiceTest {
    private final UUID caster = UUID.randomUUID();
    private final UUID target = UUID.randomUUID();
    private final Map<String, Skill> catalog = new HashMap<>();
    private boolean primary = true;
    private int submissions;
    private final GroundPoint fixed = new GroundPoint(UUID.randomUUID(), new Vec3(1, 2, 3), 20);
    private GroundPoint rendered;
    private double lastAmount;
    private final CombatWorld world = new CombatWorld() {
        @Override public boolean active(UUID actor) { return actor.equals(caster) || actor.equals(target); }
        @Override public boolean canReachGround(UUID source, GroundPoint point, double range) {
            return source.equals(caster) && point.equals(fixed);
        }
        @Override public boolean pointActive(UUID source, GroundPoint point) { return fixed.equals(point); }
        @Override public UUID pointFx(Action.Fx effect, UUID source, GroundPoint point, boolean hold) {
            rendered = point;
            return null;
        }
        @Override public boolean canTarget(UUID source, UUID from, UUID victim, double range) {
            return source.equals(caster) && victim.equals(target);
        }
        @Override public Optional<UUID> nearestEnemy(UUID source, UUID from, double radius, Set<UUID> excluded) {
            return Optional.empty();
        }
        @Override public double attribute(UUID actor, String key) { return fail(); }
        @Override public DamageResult damage(DamageRequest hit) {
            assertEquals(target, hit.target());
            submissions++;
            lastAmount = hit.amount();
            return new DamageResult(DamageResult.Outcome.CANCELLED, 0);
        }
        @Override public void fx(String id, UUID from, UUID to) {}
        @Override public dev.tickstage.skill.core.geometry.AreaQuery areas() {
            return (source, center, aim, shape, limit, sight) -> List.of(target);
        }
    };
    private final SkillEngine engine = new SkillEngine(world,
            new ResourcePool(Map.of("mana", new ResourceDefinition(10, 10, 0))));
    private final PaperSkillService service = new PaperSkillService(engine, () -> catalog, () -> primary);
    private final TickstageSkillApi api = service;

    @AfterEach void close() { engine.close(); }

    @Test void explicitGroundCastsUseTheSharedMetricsAndRespectThreadAndServiceLifetimes() {
        var compiler = new dev.tickstage.skill.compiler.SkillCompiler();
        var metrics = new CastMetrics(engine, 8);
        var service = new PaperSkillService(engine, () -> catalog, () -> primary, metrics);
        assertEquals(UNKNOWN_SKILL, service.castAt(caster, fixed, "circle"));
        catalog.put("circle", compiler.compile("circle", """
                id: circle
                target: point
                cost: {mana: 4}
                release: [{fx: {id: lightning_arc, at: point}}]
                """));
        assertEquals(INVALID_TARGET, service.castAt(caster, null, "circle"));
        assertEquals(INVALID_TARGET, service.castAt(caster, new GroundPoint(caster, fixed.position(), 0), "circle"));
        assertNull(rendered);
        assertEquals(ACCEPTED, service.castAt(caster, fixed, "circle", 1));
        assertEquals(fixed, rendered);
        assertEquals(6, service.balance(caster, "mana"));
        assertEquals(3, metrics.attempts());
        assertEquals(1, metrics.accepted());
        primary = false;
        assertThrows(IllegalStateException.class, () -> service.castAt(caster, fixed, "circle"));
        primary = true;
        service.close();
        assertEquals(CLOSED, service.castAt(caster, fixed, "circle"));
        assertEquals(3, metrics.attempts());
    }

    @Test void zoneHandlesUseOriginalLevelAndRemainScopedAcrossCatalogChanges() {
        var compiler = new dev.tickstage.skill.compiler.SkillCompiler();
        catalog.put("field", compiler.compile("field", """
                id: field
                maxLevel: 3
                target: self
                release:
                  - zone:
                      key: rune
                      radius: 5
                      duration: 20t
                      interval: 10t
                      onExpire: [{damage: "skill.level + 1"}]
                """));
        catalog.put("end", compiler.compile("end", "id: end\ntarget: self\nrelease: [{endZone: rune}]"));
        assertEquals(NO_ZONE, api.cast(caster, "end"));
        assertEquals(ACCEPTED, api.cast(caster, null, "field", 3));
        catalog.clear();
        assertTrue(api.hasZone(caster, "rune"));
        assertFalse(api.endZone(target, "rune", true));
        assertTrue(api.endZone(caster, "rune", true));
        assertFalse(api.endZone(caster, "rune", true));
        assertEquals(1, submissions);
        assertEquals(4, lastAmount);
        primary = false;
        assertThrows(IllegalStateException.class, () -> api.hasZone(caster, "rune"));
        primary = true;
        service.close();
        assertThrows(IllegalStateException.class, () -> api.endZone(caster, "rune", true));
    }

    @Test void recordsOnlyCallsThatReachTheEngineAndStopsAfterClosing() {
        var metrics = new CastMetrics(engine, 8);
        var measured = new PaperSkillService(engine, () -> catalog, () -> primary, metrics);
        assertEquals(UNKNOWN_SKILL, measured.cast(caster, target, "flash"));
        assertEquals(0, metrics.attempts());
        catalog.put("flash", new Skill("flash", "Flash", 8, 0, true, 0, List.of(new Action.Fx("light"))));
        assertEquals(ACCEPTED, measured.cast(caster, target, "flash"));
        assertEquals(NOT_CHARGING, measured.release(caster));
        assertThrows(IllegalArgumentException.class, () -> measured.cast(caster, target, "flash", 2));
        measured.close();
        assertEquals(CLOSED, measured.cast(caster, target, "flash"));
        assertEquals(CLOSED, measured.release(caster));
        assertEquals(3, metrics.attempts());
        assertEquals(1, metrics.accepted());
        assertEquals(3, metrics.snapshot().count());
    }

    @Test void delegatesPolicyPaymentDamageCooldownAndSourceScopedStacks() {
        var mark = new StatusDefinition("mark", 4, 3, StatusDefinition.Refresh.RESET, List.of(), 0, null, null);
        catalog.put("strike", new Skill("strike", "Strike", 8, 0, true, 3, List.of(
                new Action.Damage(Formula.compile("5"), "physical"), new Action.Status(mark, 2, false)),
                Map.of("mana", 6d)));
        assertEquals(INVALID_CASTER, api.cast(UUID.randomUUID(), target, "strike"));
        assertEquals(INVALID_TARGET, api.cast(caster, caster, "strike"));
        assertEquals(INVALID_TARGET, api.cast(caster, "strike"));
        assertEquals(10, api.balance(caster, "mana"));
        assertEquals(ACCEPTED, api.cast(caster, target, "strike"));
        assertEquals(COOLDOWN, api.cast(caster, target, "strike"));
        assertEquals(3, api.cooldownRemaining(caster, "strike"));
        assertEquals(4, api.balance(caster, "mana"));
        assertEquals(2, api.stacks(caster, target, "mark"));
        assertEquals(0, api.stacks(target, caster, "mark"));
        for (int i = 0; i < 4; i++) engine.tick();
        assertEquals(0, api.stacks(caster, target, "mark"));
        assertEquals(INSUFFICIENT_RESOURCE, api.cast(caster, target, "strike"));
        assertEquals(1, submissions);
    }

    @Test void levelBoundsAreCheckedBeforePaymentAndUseTheLatestCatalog() {
        var release = List.<Action>of(new Action.Damage(Formula.compileSkill("skill.level"), "physical"));
        catalog.put("strike", new Skill("strike", "Strike", 8, 0, true, 0, release,
                Map.of("mana", 2d), false, null, 0, 1000));
        assertEquals(1000, api.maxLevel("strike"));
        for (int invalid : new int[]{-1, 0, 1001, Integer.MAX_VALUE})
            assertThrows(IllegalArgumentException.class, () -> api.cast(caster, target, "strike", invalid));
        assertEquals(10, api.balance(caster, "mana"));
        assertEquals(0, submissions);
        assertEquals(ACCEPTED, api.cast(caster, target, "strike", 1000));
        assertEquals(8, api.balance(caster, "mana"));
        assertEquals(1000, lastAmount);
        assertEquals(ACCEPTED, api.cast(caster, target, "strike"));
        assertEquals(6, api.balance(caster, "mana"));
        assertEquals(1, lastAmount);
        assertEquals(2, submissions);

        catalog.put("strike", new Skill("strike", "Strike", 8, 0, true, 0, release));
        assertEquals(1, api.maxLevel("strike"));
        assertThrows(IllegalArgumentException.class, () -> api.cast(caster, target, "strike", 2));
        assertEquals(ACCEPTED, api.cast(caster, target, "strike", 1));
    }

    @Test void unknownSkillAndClosedServiceTakePrecedenceOverInvalidLevels() {
        assertEquals(UNKNOWN_SKILL, api.cast(caster, target, "missing", 0));
        assertEquals(UNKNOWN_SKILL, api.cast(caster, target, null, 0));
        assertThrows(IllegalArgumentException.class, () -> api.maxLevel("missing"));
        assertThrows(IllegalArgumentException.class, () -> api.maxLevel(null));
        service.close();
        assertEquals(CLOSED, api.cast(caster, target, "missing", 0));
        assertThrows(IllegalStateException.class, () -> api.maxLevel("missing"));
    }

    @Test void selfTargetResolutionWindupAndInterruptionStayInEngine() {
        catalog.put("aura", new Skill("aura", "Aura", 8, 5, true, 3,
                List.of(new Action.Fx("light")), Map.of(), true));
        assertEquals(INVALID_TARGET, api.cast(caster, target, "aura"));
        assertEquals(ACCEPTED, api.cast(caster, "aura"));
        assertEquals(BUSY, api.cast(caster, "aura"));
        assertTrue(api.interrupt(caster));
        assertFalse(api.interrupt(caster));
        assertEquals(0, engine.activeCasts());
    }

    @Test void resolvesLatestCatalogAndReturnsDetachedReadOnlySnapshots() {
        var skill = new Skill("flash", "Flash", 8, 0, true, 0, List.of(new Action.Fx("light")));
        assertEquals(UNKNOWN_SKILL, api.cast(caster, target, "flash"));
        assertThrows(IllegalArgumentException.class, () -> api.cooldownRemaining(caster, "flash"));
        assertThrows(IllegalArgumentException.class, () -> api.balance(caster, "invalid"));
        catalog.put("flash", skill);
        var snapshot = api.skillIds();
        assertEquals(ACCEPTED, api.cast(caster, target, "flash"));
        catalog.clear();
        assertEquals(UNKNOWN_SKILL, api.cast(caster, target, "flash"));
        assertTrue(api.skillIds().isEmpty());
        assertEquals(Set.of("flash"), snapshot);
        assertThrows(UnsupportedOperationException.class, snapshot::clear);
    }

    @Test void threadGuardAndDisablePreventStaleAccessWithoutClosingSharedEngine() {
        primary = false;
        assertThrows(IllegalStateException.class, () -> api.cast(caster, target, "flash"));
        assertThrows(IllegalStateException.class, () -> api.cast(caster, target, "flash", 0));
        assertQueriesBlocked();
        assertThrows(IllegalStateException.class, service::close);
        primary = true;
        service.close();
        service.close();
        catalog.put("flash", new Skill("flash", "Flash", 8, 0, true, 0, List.of(new Action.Fx("light"))));
        assertEquals(CLOSED, api.cast(caster, target, "flash"));
        assertQueriesBlocked();
        var replacement = new PaperSkillService(engine, () -> catalog, () -> primary);
        assertEquals(ACCEPTED, replacement.cast(caster, target, "flash"));
        assertEquals(CLOSED, api.cast(caster, target, "flash"));
    }

    private void assertQueriesBlocked() {
        assertThrows(IllegalStateException.class, api::skillIds);
        assertThrows(IllegalStateException.class, () -> api.maxLevel("flash"));
        assertThrows(IllegalStateException.class, () -> api.interrupt(caster));
        assertThrows(IllegalStateException.class, () -> api.balance(caster, "mana"));
        assertThrows(IllegalStateException.class, () -> api.stacks(caster, target, "mark"));
        assertThrows(IllegalStateException.class, () -> api.cooldownRemaining(caster, "flash"));
    }
}
