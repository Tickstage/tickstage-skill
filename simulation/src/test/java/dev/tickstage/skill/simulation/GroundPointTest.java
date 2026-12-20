package dev.tickstage.skill.simulation;

import dev.tickstage.skill.core.*;
import dev.tickstage.skill.core.geometry.*;
import dev.tickstage.skill.core.projectile.Aabb;
import dev.tickstage.skill.core.projectile.Vec3;
import dev.tickstage.skill.core.resource.ResourceDefinition;
import dev.tickstage.skill.core.zone.ZoneSpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.*;

import static dev.tickstage.skill.core.CastResult.*;
import static org.junit.jupiter.api.Assertions.*;

class GroundPointTest {
    private final SkillSimulation sim = new SkillSimulation(Map.of("mana", new ResourceDefinition(40, 40, 0)));
    private final SkillEngine engine = sim.engine();
    private final UUID actor = sim.spawn("blue", 100, 0, 2, 0);
    private final UUID enemy = sim.spawn("red", 100, 6, 1, 0);
    private final Action.Fx sign = new Action.Fx("circle", Action.Fx.Anchor.POINT);
    private final Action hit = new Action.Damage(Formula.compile("4"), "magic");
    private final AreaShape shape = new AreaShape.Cylinder(2, 4);
    private final Action.Area area = new Action.Area(shape, AreaAnchor.POINT, 8, true, List.of(hit), AreaTarget.ENEMIES, AreaQuery.Selection.DEFAULT);
    private final Action.Zone zone = new Action.Zone(new ZoneSpec(shape, AreaAnchor.POINT, 8, true, 10, 2,
                List.of(), List.of(hit), List.of(), List.of(hit),
                "field", AreaTarget.ENEMIES, null, null, AreaQuery.Selection.DEFAULT));

    @BeforeEach void floor() {
        sim.projectileWorld().addObstacle(new Aabb(new Vec3(-30, -1, -30), new Vec3(30, 0, 30)));
        sim.face(actor, 6, -2, 0);
    }

    @AfterEach void close() { sim.close(); }

    private Skill skill(int ticks, Action... actions) {
        return new Skill("circle", "circle", 10, new Skill.Preparation(ticks, true, null, ticks > 0 ? sign : null),
                10, List.of(actions), Map.of("mana", 7d), Skill.Target.POINT, 2, 5);
    }

    @Test void locksBeforeWindupAndKeepsCoordinatesAfterMovingTurningAndDelay() {
        var skill = skill(3, sign, area, new Action.Delay(2), area);
        assertEquals(INVALID_TARGET, engine.cast(actor, enemy, skill));
        assertTrue(sim.pointEffects().isEmpty());
        assertEquals(ACCEPTED, engine.cast(actor, null, skill));
        var warning = sim.pointEffects().getFirst();
        assertTrue(warning.hold());
        assertEquals(6, warning.point().position().x(), 1e-8);
        assertEquals(-90, warning.point().yaw(), 1e-6);
        sim.face(actor, -1, 1, 0);
        sim.advance(3);
        assertEquals(96, sim.health(enemy));
        assertEquals(33, engine.balance(actor, "mana"));
        var release = sim.pointEffects().getLast();
        assertFalse(release.hold());
        assertEquals(warning.point(), release.point());
        sim.move(actor, -20, 2, 0);
        sim.advance(2);
        assertEquals(92, sim.health(enemy));
        assertTrue(sim.errors().isEmpty());
    }

    @Test void rejectsSkyWallsAndDistantSurfacesAndCanHitTheTopOfASlab() {
        var skill = skill(0, sign);
        sim.face(actor, 1, 1, 0);
        assertEquals(INVALID_TARGET, engine.cast(actor, null, skill));
        sim.face(actor, 12, -2, 0);
        assertEquals(INVALID_TARGET, engine.cast(actor, null, skill));
        sim.face(actor, 6, -2, 0);
        sim.projectileWorld().addObstacle(new Aabb(new Vec3(2, 0, -1), new Vec3(3, 3, 1)));
        assertEquals(INVALID_TARGET, engine.cast(actor, null, skill));
        assertEquals(40, engine.balance(actor, "mana"));
        assertEquals(0, engine.cooldownRemaining(actor, skill.id()));
        sim.projectileWorld().clearObstacles();
        sim.projectileWorld().addObstacle(new Aabb(new Vec3(4, 0, -1), new Vec3(5, .5, 1)));
        assertEquals(ACCEPTED, engine.cast(actor, null, skill));
        assertEquals(.5, sim.pointEffects().getFirst().point().position().y());
    }

    @Test void explicitPointsShareAdmissionCostsAndDoNotDependOnTheFacingDirection() {
        var world = sim.pickGround(actor, 10).orElseThrow().world();
        var point = new GroundPoint(world, new Vec3(6, 0, 0), 88);
        sim.face(actor, 0, 1, 0);
        var spell = skill(0, sign, area);
        assertEquals(INVALID_TARGET, engine.castAt(actor, null, spell, 1));
        assertEquals(INVALID_TARGET, engine.castAt(actor, point, new Skill("other", "other", 10, new Skill.Preparation(0, true, null, null), 0,
                List.of(hit), java.util.Map.of(), Skill.Target.ENEMY, 0, 1), 1));
        for (var invalid : List.of(new GroundPoint(UUID.randomUUID(), point.position(), 0),
                new GroundPoint(world, new Vec3(6, .1, 0), 0),
                new GroundPoint(world, new Vec3(6, -1, 0), 0),
                new GroundPoint(world, new Vec3(11, 0, 0), 0))) {
            assertEquals(INVALID_TARGET, engine.castAt(actor, invalid, spell, 1));
        }
        sim.setGroundLoaded(false);
        assertEquals(INVALID_TARGET, engine.castAt(actor, point, spell, 1));
        sim.setGroundLoaded(true);
        assertEquals(40, engine.balance(actor, "mana"));
        assertEquals(0, engine.cooldownRemaining(actor, spell.id()));
        assertEquals(ACCEPTED, engine.castAt(actor, point, spell, 1));
        assertEquals(point, sim.pointEffects().getFirst().point());
        assertEquals(96, sim.health(enemy));
        assertEquals(33, engine.balance(actor, "mana"));
        assertEquals(COOLDOWN, engine.cast(actor, null, spell));
        assertEquals(COOLDOWN, engine.castAt(actor, point, spell, 1));
    }

    @Test void aRevokedGroundCastCannotPayOnEitherManualOrAutomaticRelease() {
        var point = sim.pickGround(actor, 10).orElseThrow();
        var spell = new Skill("charged", "charged", 10,
                new Skill.Preparation(0, true, new Charge(1, 4, 2), sign), 10,
                List.of(area), Map.of("mana", 10d), Skill.Target.POINT, 2, 3);
        for (boolean manual : List.of(true, false)) {
            long started = engine.currentTick();
            assertEquals(ACCEPTED, engine.castAtChecked(actor, point, spell, 2,
                    () -> engine.currentTick() == started));
            sim.advance(1);
            if (manual) assertEquals(NOT_AUTHORIZED, engine.release(actor));
            sim.advance(4);
            assertEquals(40, engine.balance(actor, "mana"));
            assertEquals(0, engine.cooldownRemaining(actor, spell.id()));
            assertEquals(0, engine.recoveryRemaining(actor));
            assertEquals(0, engine.pendingTasks());
            assertEquals(100, sim.health(enemy));
        }
    }

    @Test void forcedCancellationStopsDelayedActionsButNotAnAlreadyPaidField() {
        var point = sim.pickGround(actor, 10).orElseThrow();
        var spell = skill(0, zone, new Action.Delay(3), area);
        assertEquals(ACCEPTED, engine.castAtChecked(actor, point, spell, 1, () -> true));
        assertTrue(engine.cancel(actor));
        assertFalse(engine.cancel(actor));
        assertTrue(engine.hasZone(actor, "field"));
        assertEquals(33, engine.balance(actor, "mana"));
        assertEquals(10, engine.cooldownRemaining(actor, spell.id()));
        sim.advance(2);
        assertTrue(sim.health(enemy) < 100);
        double afterPulse = sim.health(enemy);
        sim.advance(1);
        assertEquals(afterPulse, sim.health(enemy));
        assertEquals(0, engine.pendingTasks());
    }

    @Test void explicitChargeRechecksTargetAndUsesTheAuthorizedLevelOnRelease() {
        var point = sim.pickGround(actor, 10).orElseThrow();
        sim.face(actor, 0, 1, 0);
        var charged = new Skill("charged", "charged", 10,
                new Skill.Preparation(0, true, new Charge(1, 4, 2), sign), 10,
                List.of(new Action.Area(shape, AreaAnchor.POINT, 8, true, List.of(
                        new Action.Damage(Formula.compileSkill("skill.level"), "magic")), AreaTarget.ENEMIES, AreaQuery.Selection.DEFAULT)),
                Map.of("mana", 10d), Skill.Target.POINT, 0, 3);
        assertEquals(ACCEPTED, engine.castAt(actor, point, charged, 3));
        sim.advance(1);
        sim.projectileWorld().addObstacle(new Aabb(new Vec3(2, 0, -1), new Vec3(3, 3, 1)));
        assertEquals(INVALID_TARGET, engine.release(actor));
        assertEquals(40, engine.balance(actor, "mana"));
        assertEquals(INVALID_TARGET, engine.castAt(actor, point, charged, 3));
        sim.projectileWorld().clearObstacles();
        floor();
        assertEquals(ACCEPTED, engine.castAt(actor, point, charged, 3));
        sim.advance(4);
        assertEquals(30, engine.balance(actor, "mana"));
        assertEquals(94, sim.health(enemy));
        assertTrue(sim.errors().isEmpty());
    }

    @Test void paymentRechecksSupportRangeAndVisibilityWithoutRetargeting() {
        var spell = skill(2, zone);
        assertEquals(ACCEPTED, engine.cast(actor, null, spell));
        sim.projectileWorld().clearObstacles();
        sim.advance(2);
        floor();
        assertEquals(ACCEPTED, engine.cast(actor, null, spell));
        sim.move(actor, -20, 2, 0);
        sim.advance(2);
        sim.move(actor, 0, 2, 0);
        assertEquals(ACCEPTED, engine.cast(actor, null, spell));
        sim.projectileWorld().addObstacle(new Aabb(new Vec3(2, 0, -1), new Vec3(3, 3, 1)));
        sim.advance(2);
        assertEquals(0, engine.activeZones());
        assertEquals(0, engine.activeCasts());
        assertEquals(0, engine.recoveryRemaining(actor));
        assertEquals(0, engine.cooldownRemaining(actor, spell.id()));
        assertEquals(40, engine.balance(actor, "mana"));
    }

    @Test void zoneMembershipAndEarlyDetonationUseTheFixedCenterAndSight() {
        UUID outside = sim.spawn("red", 100, 10, 1, 0);
        UUID shielded = sim.spawn("red", 100, 6, 1, 1.5);
        sim.projectileWorld().addObstacle(new Aabb(new Vec3(5, 0, .5), new Vec3(7, 3, 1)));
        assertEquals(ACCEPTED, engine.cast(actor, null, skill(0, zone)));
        sim.move(actor, 10, 1, 0);
        sim.advance(2);
        assertEquals(96, sim.health(enemy));
        assertEquals(100, sim.health(outside));
        assertEquals(100, sim.health(shielded));
        sim.move(outside, 5, 1, 0);
        sim.move(enemy, 10, 1, 0);
        assertTrue(engine.endZone(actor, "field", true));
        sim.advance(20);
        assertEquals(96, sim.health(outside));
        assertEquals(96, sim.health(enemy));
        assertEquals(100, sim.health(shielded));
        assertEquals(0, engine.activeZones());
    }

    @Test void unloadedTerrainCancelsDelayedHitsAndDoesNotResumeOrDetonate() {
        assertEquals(ACCEPTED, engine.cast(actor, null, skill(0, zone, new Action.Delay(3), area)));
        assertTrue(engine.hasZone(actor, "field"));
        sim.setGroundLoaded(false);
        sim.advance(3);
        assertEquals(0, engine.activeZones());
        assertFalse(engine.endZone(actor, "field", true));
        sim.setGroundLoaded(true);
        sim.advance(20);
        assertEquals(100, sim.health(enemy));
        assertEquals(0, engine.pendingTasks());
        assertEquals(33, engine.balance(actor, "mana"));
    }

    @Test void targetedPartyHealingAndExtensionOriginsUseTheGroundVolume() {
        var ally = sim.spawn("blue", 100, 60, 6, 1, 0);
        var heal = new Action.Area(shape, AreaAnchor.POINT, 8, true, List.of(new Action.Heal(Formula.compile("5"), false)), AreaTarget.PARTY, AreaQuery.Selection.DEFAULT);
        var mark = new Action.Extension("demo:mark", Map.of(), Map.of());
        var calls = new ArrayList<ExtensionCall>();
        sim.register(mark.signature(), calls::add);
        var field = new Action.Zone(new ZoneSpec(shape, AreaAnchor.POINT, 8, true, 3, 1,
                List.of(), List.of(mark, new Action.Fx("hit", Action.Fx.Anchor.ORIGIN)), List.of(), List.of(),
                "pulse", AreaTarget.ENEMIES, null, null, AreaQuery.Selection.DEFAULT));
        assertEquals(ACCEPTED, engine.cast(actor, null, skill(0, heal, field)));
        sim.advance(4);
        assertEquals(65, sim.health(ally));
        assertEquals(3, calls.size());
        assertEquals(3, sim.pointEffects().size());
        assertEquals(enemy, calls.getFirst().target());
        assertEquals(actor, calls.getFirst().origin());
        assertEquals(sim.pointEffects().getFirst().point(), calls.getFirst().pointOrigin());
        assertTrue(sim.errors().isEmpty());
    }
}
