package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.CastResult;
import dev.tickstage.skill.core.CastStatus;
import dev.tickstage.skill.core.CastStatus.Phase;
import dev.tickstage.skill.core.CombatWorld;
import dev.tickstage.skill.core.Charge;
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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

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
            return search -> List.of(target);
        }
    };
    private final SkillEngine engine = new SkillEngine(world,
            new ResourcePool(Map.of("mana", new ResourceDefinition(10, 10, 0))));
    private final PaperSkillService service = new PaperSkillService(engine, () -> catalog, () -> primary);
    private final TickstageSkillApi api = service;

    @AfterEach void close() { engine.close(); }

    @Test void guardedCastsRejectExceptionsReentryAndRevokedAuthorizationBeforePayment() {
        var metrics = new CastMetrics(engine, 8);
        var guarded = new PaperSkillService(engine, () -> catalog, () -> primary, metrics);
        catalog.put("bolt", new Skill("bolt", "Bolt", 8, new Skill.Preparation(1, false, null, null), 4,
                List.of(new Action.Damage(Formula.compile("1"), "physical")), Map.of("mana", 4d), Skill.Target.ENEMY, 0, 1));
        catalog.put("circle", new Skill("circle", "Circle", 8, new Skill.Preparation(1, false, null, null),
                4, List.of(new Action.Fx("lightning_arc", Action.Fx.Anchor.POINT)), Map.of("mana", 4d),
                Skill.Target.POINT, 0, 1));
        for (boolean point : List.of(false, true)) {
            String id = point ? "circle" : "bolt";
            Function<BooleanSupplier, TickstageSkillApi.Result> attempt =
                    permit -> point ? guarded.castAt(caster, fixed, id, 1, permit)
                            : guarded.cast(caster, target, id, 1, permit);
            assertThrows(NullPointerException.class, () -> attempt.apply(null));
            assertEquals(NOT_AUTHORIZED, attempt.apply(() -> false));
            assertEquals(NOT_AUTHORIZED, attempt.apply(() -> { throw new IllegalStateException("unavailable"); }));
            var allowed = new AtomicBoolean(true);
            assertEquals(ACCEPTED, attempt.apply(() -> {
                assertEquals(BUSY, attempt.apply(() -> true));
                return allowed.get();
            }));
            allowed.set(false);
            engine.tick();
            assertEquals(0, engine.activeCasts());
            assertEquals(0, api.cooldownRemaining(caster, id));
            assertEquals(10, api.balance(caster, "mana"));
            assertNull(rendered);
            assertEquals(0, submissions);
        }
        assertEquals(10, metrics.attempts());
        assertEquals(2, metrics.accepted());
    }

    @Test void manualAndAutomaticChargeReleaseRecheckTheCaller() {
        catalog.put("charge", new Skill("charge", "Charge", 8, new Skill.Preparation(0, false, new Charge(0, 2, 2), null), 4,
                List.of(new Action.Damage(Formula.compile("1"), "physical")), Map.of("mana", 4d), Skill.Target.ENEMY, 0, 1));
        for (boolean manual : List.of(true, false)) {
            var allowed = new AtomicBoolean(true);
            assertEquals(ACCEPTED, api.cast(caster, target, "charge", 1, allowed::get));
            allowed.set(false);
            if (manual) assertEquals(NOT_AUTHORIZED, api.release(caster));
            else { engine.tick(); engine.tick(); }
            assertEquals(0, engine.activeCasts());
            assertEquals(0, api.cooldownRemaining(caster, "charge"));
            assertEquals(10, api.balance(caster, "mana"));
            assertEquals(0, submissions);
        }
    }

    @Test void forcedCancelStopsUninterruptibleCastsAndScheduledStepsWithoutRefund() {
        var hit = new Action.Damage(Formula.compile("1"), "physical");
        catalog.put("burst", new Skill("burst", "Burst", 8, new Skill.Preparation(1, false, null, null), 5,
                List.of(hit, new Action.Delay(1), hit), Map.of("mana", 4d), Skill.Target.ENEMY, 0, 1));
        assertEquals(ACCEPTED, api.cast(caster, target, "burst"));
        assertEquals("burst", engine.activeSkillId(caster));
        assertFalse(api.interrupt(caster));
        assertTrue(api.cancel(caster));
        assertNull(engine.activeSkillId(caster));
        assertFalse(api.cancel(caster));
        assertEquals(10, api.balance(caster, "mana"));
        assertEquals(0, engine.pendingTasks());
        assertEquals(ACCEPTED, api.cast(caster, target, "burst"));
        engine.tick();
        assertEquals(1, submissions);
        assertTrue(api.cancel(caster));
        assertEquals(0, engine.pendingTasks());
        assertEquals(6, api.balance(caster, "mana"));
        assertEquals(5, api.cooldownRemaining(caster, "burst"));
        engine.tick();
        assertEquals(1, submissions);
    }

    @Test void releasedZoneSurvivesCancellationOfItsRemainingTimeline() {
        catalog.put("field", new dev.tickstage.skill.compiler.SkillCompiler().compile("field", """
                id: field
                target: self
                release:
                  - zone:
                      key: rune
                      radius: 5
                      duration: 20t
                      interval: 10t
                      onExpire: [{damage: 2}]
                  - delay: 2t
                  - endZone: rune
                """));
        assertEquals(ACCEPTED, api.cast(caster, "field"));
        assertTrue(api.cancel(caster));
        engine.tick();
        engine.tick();
        assertTrue(api.hasZone(caster, "rune"));
        assertTrue(api.endZone(caster, "rune", true));
        assertEquals(1, submissions);
    }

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
        catalog.put("flash", SkillFixture.enemy("flash", "Flash", 8, List.of(new Action.Fx("light"))));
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
        catalog.put("strike", new Skill("strike", "Strike", 8, new Skill.Preparation(0, true, null, null), 3,
                List.of(
                new Action.Damage(Formula.compile("5"), "physical"), new Action.Status(mark, 2, false)), Map.of("mana", 6d), Skill.Target.ENEMY, 0, 1));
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
        catalog.put("strike", new Skill("strike", "Strike", 8, new Skill.Preparation(0, true, null, null), 0,
                release, Map.of("mana", 2d), Skill.Target.ENEMY, 0, 1000));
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

        catalog.put("strike", SkillFixture.enemy("strike", "Strike", 8, release));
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
        catalog.put("aura", new Skill("aura", "Aura", 8, new Skill.Preparation(5, true, null, null), 3,
                List.of(new Action.Fx("light")), Map.of(), Skill.Target.SELF, 0, 1));
        assertEquals(INVALID_TARGET, api.cast(caster, target, "aura"));
        assertEquals(ACCEPTED, api.cast(caster, "aura"));
        assertEquals(BUSY, api.cast(caster, "aura"));
        assertTrue(api.interrupt(caster));
        assertFalse(api.interrupt(caster));
        assertEquals(0, engine.activeCasts());
    }

    @Test void resolvesLatestCatalogAndReturnsDetachedReadOnlySnapshots() {
        var skill = SkillFixture.enemy("flash", "Flash", 8, List.of(new Action.Fx("light")));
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
        catalog.put("flash", SkillFixture.enemy("flash", "Flash", 8, List.of(new Action.Fx("light"))));
        assertEquals(CLOSED, api.cast(caster, target, "flash"));
        assertQueriesBlocked();
        var replacement = new PaperSkillService(engine, () -> catalog, () -> primary);
        assertEquals(ACCEPTED, replacement.cast(caster, target, "flash"));
        assertEquals(CLOSED, api.cast(caster, target, "flash"));
    }

    @Test void instantTimelineHasEveryPhaseAndDoesNotWaitForDerivedObjects() {
        catalog.put("field", new dev.tickstage.skill.compiler.SkillCompiler().compile("field", """
                id: field
                target: self
                release:
                  - spawn: {group: blades, count: 2, lifetime: 2t, initial: hover, verbs: {}}
                """));
        var all = new ArrayList<CastStatus>();
        var mine = new ArrayList<CastStatus>();
        api.subscribeCasts(all::add);
        var token = api.subscribeCasts(caster, mine::add);
        assertEquals(NOT_AUTHORIZED, api.cast(caster, null, "field", 1, () -> false));
        assertTrue(all.isEmpty());
        var handle = api.castTracked(caster, null, "field", 1).handle();
        assertEquals(List.of(Phase.PREPARING, Phase.RELEASED, Phase.ENDED),
                mine.stream().map(CastStatus::phase).toList());
        assertTrue(mine.stream().allMatch(s -> s.handle() == handle));
        assertEquals(-1, mine.getFirst().releasedAt());
        assertEquals(-1, mine.get(1).endedAt());
        assertEquals(0, mine.get(1).objects());
        assertEquals(0, mine.getLast().endedAt());
        assertEquals(2, mine.getLast().objects());
        assertEquals(ACCEPTED, api.cast(target, "field"));
        engine.tick();
        engine.tick();
        assertEquals(6, all.size());
        assertEquals(3, mine.size());
        assertEquals(0, api.status(handle).objects());
        assertEquals(2, mine.getLast().objects());
        token.close();
        token.close();
        assertEquals(CastResult.ACCEPTED, engine.cast(caster, null, catalog.get("field")));
        assertEquals(3, mine.size());
        assertEquals(9, all.size());
    }

    @Test void lifecycleCallbacksIsolateFailuresAndCannotReenterOrMutateCasts() {
        catalog.put("bolt", new Skill("bolt", "Bolt", 8, new Skill.Preparation(1, true, null, null), 0,
                List.of(new Action.Damage(Formula.compile("1"), "physical")), Map.of(), Skill.Target.ENEMY, 0, 1));
        var seen = new ArrayList<Phase>();
        var once = new TickstageSkillApi.Subscription[1];
        once[0] = api.subscribeCasts(e -> {
            once[0].close();
            throw new IllegalStateException("Listener unavailable");
        });
        api.subscribeCasts(e -> {
            seen.add(e.phase());
            assertFalse(api.interrupt(caster));
            assertFalse(api.cancel(caster));
            assertEquals(0, api.clearOwned(caster));
            assertFalse(api.clearCast(e.handle()));
            assertEquals(BUSY, api.cast(caster, target, "bolt"));
            assertEquals(BUSY, api.release(caster));
        });
        assertEquals(ACCEPTED, api.cast(caster, target, "bolt"));
        assertTrue(api.interrupt(caster));
        assertEquals(ACCEPTED, api.cast(caster, target, "bolt"));
        assertTrue(api.cancel(caster));
        assertEquals(ACCEPTED, api.cast(caster, target, "bolt"));
        engine.tick();
        assertEquals(List.of(Phase.PREPARING, Phase.INTERRUPTED, Phase.PREPARING, Phase.CANCELLED,
                Phase.PREPARING, Phase.RELEASED, Phase.ENDED), seen);
        assertEquals(1, submissions);
    }

    @Test void groundRevocationAndUnsubscriptionAreOrderedAndThreadConfined() {
        catalog.put("circle", new dev.tickstage.skill.compiler.SkillCompiler().compile("circle", """
                id: circle
                target: point
                cast: {duration: 1t}
                release: [{fx: {id: lightning_arc, at: point}}]
                """));
        var events = new ArrayList<CastStatus>();
        var other = new ArrayList<CastStatus>();
        var later = new TickstageSkillApi.Subscription[1];
        var subscription = api.subscribeCasts(event -> {
            events.add(event);
            later[0].close();
        });
        later[0] = api.subscribeCasts(other::add);
        var allowed = new AtomicBoolean(true);
        var handle = api.castAtTracked(caster, fixed, "circle", 1, allowed::get).handle();
        allowed.set(false);
        engine.tick();
        assertEquals(List.of(Phase.PREPARING, Phase.FAILED), events.stream().map(CastStatus::phase).toList());
        assertEquals(CastResult.NOT_AUTHORIZED, events.getLast().result());
        assertSame(handle, events.getLast().handle());
        assertTrue(other.isEmpty());
        primary = false;
        assertThrows(IllegalStateException.class, subscription::close);
        assertThrows(IllegalStateException.class, () -> api.subscribeCasts(events::add));
        primary = true;
        service.close();
        subscription.close();
        assertThrows(IllegalStateException.class, () -> api.subscribeCasts(events::add));
        assertEquals(CastResult.ACCEPTED, engine.castAt(caster, fixed, catalog.get("circle"), 1));
        engine.tick();
        assertEquals(2, events.size());
    }

    @Test void trackedAdmissionsKeepTheirOwnIdentityAndCountEachAttemptOnce() {
        var metrics = new CastMetrics(engine, 8);
        var measured = new PaperSkillService(engine, () -> catalog, () -> primary, metrics);
        var compiler = new dev.tickstage.skill.compiler.SkillCompiler();
        catalog.put("cast", compiler.compile("cast", """
                id: cast
                target: self
                cast: {duration: 2t, interruptible: false}
                cost: {mana: 4}
                release: [{fx: {id: lightning_arc, at: caster}}]
                """));
        var allowed = new AtomicBoolean(true);
        var initial = measured.castTracked(caster, null, "cast", 1, () -> {
            assertNull(measured.castTracked(caster, null, "cast", 1).handle());
            return allowed.get();
        });
        assertEquals(ACCEPTED, initial.result());
        assertEquals(Phase.PREPARING, measured.status(initial.handle()).phase());
        var rejected = measured.castTracked(caster, null, "cast", 1);
        assertEquals(BUSY, rejected.result());
        assertNull(rejected.handle());
        assertEquals(3, metrics.attempts());
        assertEquals(1, metrics.accepted());
        allowed.set(false);
        engine.tick();
        engine.tick();
        assertEquals(Phase.FAILED, measured.status(initial.handle()).phase());
        assertEquals(CastResult.NOT_AUTHORIZED, measured.status(initial.handle()).result());
        assertEquals(10, measured.balance(caster, "mana"));
        var retry = measured.castTracked(caster, null, "cast", 1);
        assertNotEquals(initial.handle(), retry.handle());
        assertFalse(measured.clearCast(initial.handle()));
        assertEquals(Phase.PREPARING, measured.status(retry.handle()).phase());
        assertTrue(measured.cancel(caster));
        assertEquals(Phase.CANCELLED, measured.status(retry.handle()).phase());
    }

    @Test void trackedGroundCastsRecheckPermitAndRejectStaleServiceAccess() {
        var compiler = new dev.tickstage.skill.compiler.SkillCompiler();
        catalog.put("circle", compiler.compile("circle", """
                id: circle
                target: point
                cast: {duration: 1t}
                release: [{fx: {id: lightning_arc, at: point}}]
                """));
        var allowed = new AtomicBoolean(true);
        var first = api.castAtTracked(caster, fixed, "circle", 1, allowed::get);
        assertEquals(ACCEPTED, first.result());
        allowed.set(false);
        engine.tick();
        assertNull(rendered);
        assertEquals(CastResult.NOT_AUTHORIZED, api.status(first.handle()).result());
        var second = api.castAtTracked(caster, fixed, "circle", 1);
        assertNotEquals(first.handle(), second.handle());
        engine.tick();
        assertEquals(fixed, rendered);
        assertEquals(Phase.ENDED, api.status(second.handle()).phase());
        assertNull(api.castAtTracked(caster, null, "circle", 1).handle());
        assertNull(api.castTracked(caster, null, "missing", 1).handle());
        primary = false;
        assertThrows(IllegalStateException.class, () -> api.status(second.handle()));
        assertThrows(IllegalStateException.class, () -> api.clearCast(second.handle()));
        assertThrows(IllegalStateException.class, () -> api.clearOwned(caster));
        assertThrows(IllegalStateException.class, () -> api.castTracked(caster, null, "circle", 1));
        assertThrows(IllegalStateException.class, () -> api.castAtTracked(caster, fixed, "circle", 1));
        primary = true;
        service.close();
        assertEquals(CLOSED, api.castAtTracked(caster, fixed, "circle", 1).result());
        assertEquals(CLOSED, api.castTracked(caster, null, "circle", 1).result());
        assertThrows(IllegalStateException.class, () -> api.status(second.handle()));
        assertThrows(IllegalStateException.class, () -> api.clearCast(second.handle()));
        assertThrows(IllegalStateException.class, () -> api.clearOwned(caster));
    }

    @Test void targetedCleanupCannotAffectSiblingCastsOtherOwnersOrAnotherEngine() {
        catalog.put("field", new dev.tickstage.skill.compiler.SkillCompiler().compile("field", """
                id: field
                target: self
                release:
                  - spawn: {group: blades, count: 2, lifetime: 5s, initial: hover, verbs: {}}
                  - zone: {at: caster, radius: 1, duration: 5s, interval: 10t, onExpire: [{damage: 1}]}
                """));
        var first = api.castTracked(caster, null, "field", 1).handle();
        var second = api.castTracked(caster, null, "field", 1).handle();
        var other = api.castTracked(target, null, "field", 1).handle();
        assertEquals(2, api.status(first).objects());
        assertEquals(1, api.status(first).zones());
        assertNotEquals(first, second);
        assertFalse(api.cancel(caster));
        try (var next = new SkillEngine(world)) {
            var replacement = new PaperSkillService(next, () -> catalog, () -> true);
            var foreign = replacement.castTracked(caster, null, "field", 1).handle();
            assertNull(api.status(foreign));
            assertFalse(api.clearCast(foreign));
            assertNull(replacement.status(first));
            assertFalse(replacement.clearCast(first));
            assertEquals(2, replacement.status(foreign).objects());
        }
        catalog.clear();
        assertTrue(api.clearCast(first));
        assertFalse(api.clearCast(first));
        assertEquals(2, api.status(second).objects());
        assertEquals(1, api.status(second).zones());
        assertEquals(3, api.clearOwned(caster));
        assertEquals(0, api.clearOwned(caster));
        assertEquals(2, api.status(other).objects());
        assertEquals(1, api.status(other).zones());
        engine.forget(target);
        assertFalse(api.clearCast(other));
        assertEquals(0, engine.activeObjects());
        assertEquals(0, engine.activeZones());
        assertEquals(0, submissions);
    }

    private void assertQueriesBlocked() {
        assertThrows(IllegalStateException.class, api::skillIds);
        assertThrows(IllegalStateException.class, () -> api.maxLevel("flash"));
        assertThrows(IllegalStateException.class, () -> api.interrupt(caster));
        assertThrows(IllegalStateException.class, () -> api.cancel(caster));
        assertThrows(IllegalStateException.class, () -> api.balance(caster, "mana"));
        assertThrows(IllegalStateException.class, () -> api.stacks(caster, target, "mark"));
        assertThrows(IllegalStateException.class, () -> api.cooldownRemaining(caster, "flash"));
    }

    @Test void metadataReadsCurrentPackAndRejectsUnknownLevels() {
        var compiler = new dev.tickstage.skill.compiler.SkillCompiler();
        catalog.put("wave", compiler.compile("wave", "id: wave\ntarget: {type: enemy, range: 12}\nrelease: [{damage: 1}]"));
        assertEquals("enemy", api.targetType("wave"));
        assertEquals(12, api.range("wave", 1));
        assertEquals(-1, api.range("wave", 2));
        catalog.clear();
        assertEquals("", api.targetType("wave"));
        assertEquals(-1, api.range("wave", 1));
    }

    @Test void interruptOnlyStopsTheMatchingInterruptiblePreparation() {
        var acts = List.<Action>of(new Action.Delay(3), new Action.Damage(Formula.compile("1"), "physical"));
        catalog.put("wave", new Skill("wave", "Wave", 8, new Skill.Preparation(1, true, null, null), 0,
                acts, java.util.Map.of(), Skill.Target.ENEMY, 0, 1));
        catalog.put("fixed", new Skill("fixed", "Fixed", 8, new Skill.Preparation(1, false, null, null), 0,
                acts, java.util.Map.of(), Skill.Target.ENEMY, 0, 1));
        var old = api.castTracked(caster, target, "wave", 1).handle();
        assertEquals(1, engine.clearSkills(Set.of("wave")));
        var active = api.castTracked(caster, target, "wave", 1).handle();
        assertFalse(api.interruptCast(null));
        assertFalse(api.interruptCast(old));
        assertFalse(api.clearCast(old));
        try (var other = new SkillEngine(world)) {
            var replacement = new PaperSkillService(other, () -> catalog, () -> true);
            var foreign = replacement.castTracked(caster, target, "wave", 1).handle();
            assertFalse(api.interruptCast(foreign));
            assertFalse(replacement.interruptCast(active));
        }
        assertTrue(api.interruptCast(active));
        assertEquals(Phase.INTERRUPTED, api.status(active).phase());
        assertFalse(api.interruptCast(active));
        var fixedCast = api.castTracked(caster, target, "fixed", 1).handle();
        assertFalse(api.interruptCast(fixedCast));
        assertTrue(api.clearCast(fixedCast));
        var released = api.castTracked(caster, target, "wave", 1).handle();
        engine.tick();
        assertEquals(Phase.RELEASED, api.status(released).phase());
        assertFalse(api.interruptCast(released));
        assertTrue(api.clearCast(released));
        for (int i = 0; i < 5; i++) engine.tick();
        assertEquals(0, submissions);
        service.close();
        assertFalse(api.interruptCast(active));
    }
}
