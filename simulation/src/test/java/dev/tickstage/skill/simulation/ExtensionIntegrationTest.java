package dev.tickstage.skill.simulation;

import dev.tickstage.skill.core.geometry.AreaQuery;
import dev.tickstage.skill.core.geometry.AreaAnchor;
import dev.tickstage.skill.core.*;
import dev.tickstage.skill.core.geometry.AreaShape;
import dev.tickstage.skill.core.geometry.AreaTarget;
import dev.tickstage.skill.core.projectile.ProjectileSpec;
import dev.tickstage.skill.core.resource.ResourceDefinition;
import dev.tickstage.skill.core.zone.ZoneSpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.*;

import static dev.tickstage.skill.core.CastResult.*;
import static org.junit.jupiter.api.Assertions.*;

class ExtensionIntegrationTest {
    private final SkillSimulation sim = new SkillSimulation(Map.of("mana", new ResourceDefinition(40, 40, 0)));
    private final SkillEngine engine = sim.engine();
    private final UUID actor = sim.spawn("a", 100, 0, 0, 0);
    private final UUID enemy = sim.spawn("b", 100, 3, 0, 0);
    private final List<ExtensionCall> calls = new ArrayList<>();
    private final Action.Extension mark = new Action.Extension("demo:mark",
            Map.of("power", Formula.compileSkill("caster.attack - skill.level * 3")), Map.of("element", "frost"));

    private Skill skill(int windup, Charge charge, Action... actions) {
        return new Skill("spell", "spell", 10, new Skill.Preparation(windup, true, charge, null), 10,
            List.of(actions), Map.of("mana", 8d), Skill.Target.ENEMY, 2, 5);
    }

    @AfterEach void close() { sim.close(); }

    @Test void preflightChecksEvenUnreachedBranchesAndRechecksBeforeCharging() {
        var hidden = new Action.Branch(Condition.compile("skill.level > 4"), List.of(mark), List.of());
        var spell = skill(2, null, new Action.Damage(Formula.compile("1"), "physical", 0, List.of(hidden)));
        assertEquals(List.of(mark.signature()), spell.extensions());
        assertEquals(EXTENSION_UNAVAILABLE, engine.cast(actor, enemy, spell));
        sim.register(new ExtensionSignature(mark.id(), Set.of("other"), Set.of("element")), calls::add);
        assertEquals(EXTENSION_UNAVAILABLE, engine.cast(actor, enemy, spell));
        sim.unregister(mark.id());
        sim.register(mark.signature(), calls::add);
        assertEquals(ACCEPTED, engine.cast(actor, enemy, spell));
        sim.unregister(mark.id());
        sim.advance(2);
        assertEquals(0, engine.cooldownRemaining(actor, spell.id()));
        assertEquals(0, engine.recoveryRemaining(actor));
        assertEquals(40, engine.balance(actor, "mana"));
        assertEquals(0, engine.activeCasts());
        assertEquals(100, sim.health(enemy));
        assertTrue(calls.isEmpty());
    }

    @Test void releasedProjectileCapturesChargeButEvaluatesSignedArgumentsAtImpact() {
        sim.register(mark.signature(), calls::add);
        sim.setAttribute(actor, "attack", 9);
        var projectile = new Action.Projectile(new ProjectileSpec(20, 10, 15, 0, 0.1, 0), List.of(mark));
        var spell = skill(0, new Charge(1, 3, 2), projectile);
        assertEquals(ACCEPTED, engine.cast(actor, enemy, spell, 2));
        sim.advance(3);
        assertEquals(0, engine.activeCasts());
        assertEquals(1, engine.activeProjectiles());
        sim.setAttribute(actor, "attack", 2);
        sim.advance(10);
        assertEquals(1, calls.size());
        var call = calls.getFirst();
        assertEquals(mark.signature(), call.signature());
        assertEquals(actor, call.caster());
        assertEquals(actor, call.origin());
        assertEquals(enemy, call.target());
        assertEquals("spell", call.skillId());
        assertTrue(call.tick() > 3);
        assertEquals(2, call.level());
        assertEquals(2, call.chargeScale());
        assertEquals(Map.of("power", -4d), call.args());
        assertEquals(Map.of("element", "frost"), call.options());
        assertThrows(UnsupportedOperationException.class, () -> call.args().clear());
        assertThrows(UnsupportedOperationException.class, () -> call.options().clear());
        assertTrue(sim.errors().isEmpty());
    }

    @Test void detachInTheFirstHitActionStopsTheRemainingProjectileBatch() {
        sim.setAttribute(actor, "attack", 3);
        sim.register(mark.signature(), call -> {
            calls.add(call);
            engine.detach(call.caster());
        });
        var next = new Action.Damage(Formula.compile("4"), "magic");
        var shot = new Action.Projectile(new ProjectileSpec(60, 10, 15, 0, 0.1, 0), List.of(mark, next));
        assertEquals(ACCEPTED, engine.cast(actor, enemy, skill(0, null, shot)));
        sim.advance(3);
        assertEquals(1, calls.size());
        assertEquals(0, engine.activeProjectiles());
        assertEquals(100, sim.health(enemy));
        assertTrue(sim.errors().isEmpty());
    }

    @Test void detachInNestedZoneFollowupStopsEvenWhenTheActorIsStillVisible() {
        sim.setAttribute(actor, "attack", 3);
        sim.register(mark.signature(), call -> engine.detach(actor));
        var hit = new Action.Damage(Formula.compile("4"), "magic");
        var branch = new Action.Branch(Condition.compile("true"), List.of(mark, hit), List.of());
        var pulse = new Action.Damage(Formula.compile("1"), "magic", 0, List.of(branch, hit));
        var zone = new Action.Zone(new ZoneSpec(new AreaShape.Sphere(4), AreaAnchor.CASTER, 4, true, 8, 2,
                List.of(), List.of(pulse), List.of(), List.of(),
                null, AreaTarget.ENEMIES, null, null, AreaQuery.Selection.DEFAULT));
        assertEquals(ACCEPTED, engine.cast(actor, enemy, skill(0, null, zone)));
        sim.advance(3);
        assertEquals(0, engine.activeZones());
        assertEquals(99, sim.health(enemy));
        assertEquals(1, sim.hits().size());
        assertTrue(sim.errors().isEmpty());
    }

    @Test void detachedTargetStopsOnlyItsOwnBatchAndCanBeHitInALaterDispatch() {
        var second = sim.spawn("b", 100, 3, 0, 1);
        sim.setAttribute(actor, "attack", 3);
        sim.register(mark.signature(), call -> {
            if (enemy.equals(call.target())) engine.detach(enemy);
        });
        var hit = new Action.Damage(Formula.compile("4"), "magic");
        var area = new Action.Area(new AreaShape.Sphere(6), AreaAnchor.CASTER, 4, true, List.of(mark, hit), AreaTarget.ENEMIES, AreaQuery.Selection.DEFAULT);
        assertEquals(ACCEPTED, engine.cast(actor, enemy, skill(0, null, area)));
        assertEquals(100, sim.health(enemy));
        assertEquals(96, sim.health(second));
        assertEquals(ACCEPTED, engine.cast(second, actor, skill(0, null, hit)));
        sim.advance(10);
        assertEquals(ACCEPTED, engine.cast(actor, enemy, skill(0, null, hit)));
        assertEquals(96, sim.health(enemy));
    }

    @Test void chainUsesThePreviousVictimAsOriginAndStopsOnCallbackCancellation() {
        UUID second = sim.spawn("b", 100, 5, 0, 0);
        sim.setAttribute(actor, "attack", 2);
        var spell = skill(0, null, new Action.Chain(3, 6, 1, List.of(mark)), new Action.Fx("end"));
        sim.register(mark.signature(), call -> {
            calls.add(call);
            assertEquals(BUSY, engine.cast(actor, enemy, spell));
            if (calls.size() == 2) engine.cancel(actor);
        });
        assertEquals(ACCEPTED, engine.cast(actor, enemy, spell));
        sim.advance(4);
        assertEquals(2, calls.size());
        assertEquals(enemy, calls.getLast().origin());
        assertEquals(second, calls.getLast().target());
        assertTrue(sim.effects().isEmpty());
        assertEquals(0, engine.pendingTasks());
        assertEquals(32, engine.balance(actor, "mana"));
    }

    @Test void callbackFailureIsIsolatedAndUnregisteredDelayedActionIsNotRetried() {
        sim.setAttribute(actor, "attack", 2);
        var spell = skill(0, null, mark, new Action.Delay(2), mark, new Action.Fx("end"));
        sim.register(mark.signature(), call -> {
            calls.add(call);
            sim.unregister(mark.id());
            throw new IllegalStateException("unknown outcome");
        });
        assertEquals(ACCEPTED, engine.cast(actor, enemy, spell));
        sim.advance(3);
        sim.register(mark.signature(), calls::add);
        sim.advance(20);
        assertEquals(1, sim.errors().size());
        assertEquals(1, calls.size());
        assertEquals(1, sim.effects().size());
        assertEquals(32, engine.balance(actor, "mana"));
    }

    @Test void zoneRechecksServiceOnEachDistinctPulse() {
        sim.setAttribute(actor, "attack", 2);
        var zone = new Action.Zone(new ZoneSpec(new AreaShape.Sphere(5), AreaAnchor.TARGET, 2, true, 8, 2,
                List.of(mark), List.of(mark), List.of(), List.of(mark),
                null, AreaTarget.ENEMIES, null, null, AreaQuery.Selection.DEFAULT));
        var spell = skill(0, null, zone);
        assertEquals(EXTENSION_UNAVAILABLE, engine.cast(actor, enemy, spell));
        sim.register(mark.signature(), calls::add);
        assertEquals(ACCEPTED, engine.cast(actor, enemy, spell));
        sim.advance(1);
        assertFalse(calls.isEmpty());
        assertEquals(enemy, calls.getFirst().origin());
        int count = calls.size();
        sim.unregister(mark.id());
        sim.advance(4);
        assertEquals(count, calls.size());
        sim.register(mark.signature(), calls::add);
        sim.advance(5);
        assertTrue(calls.size() > count);
        assertEquals(8, calls.getLast().tick());
        assertEquals(0, engine.activeZones());
    }

    @Test void invalidOrConflictingContractsAndUnverifiedFriendlyEffectsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new ExtensionSignature("mark", Set.of(), Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new ExtensionSignature("a:b", Set.of("a:b"), Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new ExtensionSignature("a:b", Set.of("x"), Set.of("x")));
        assertThrows(IllegalArgumentException.class, () -> new Action.Extension("a:b", Map.of(), Map.of("x", "a\nb")));
        assertThrows(IllegalArgumentException.class, () -> skill(0, null, mark,
                new Action.Extension(mark.id(), Map.of(), Map.of())));
        assertThrows(IllegalArgumentException.class, () -> AreaTarget.PARTY.validate(List.of(mark)));
    }
}
