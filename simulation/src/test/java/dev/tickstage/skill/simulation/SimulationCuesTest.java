package dev.tickstage.skill.simulation;

import dev.tickstage.skill.core.geometry.AreaQuery;
import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.Charge;
import dev.tickstage.skill.core.DamageRequest;
import dev.tickstage.skill.core.Formula;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.geometry.AreaAnchor;
import dev.tickstage.skill.core.geometry.AreaShape;
import dev.tickstage.skill.core.geometry.AreaTarget;
import dev.tickstage.skill.core.projectile.Aabb;
import dev.tickstage.skill.core.projectile.Vec3;
import dev.tickstage.skill.core.resource.ResourceDefinition;
import dev.tickstage.skill.core.zone.ZoneSpec;
import dev.tickstage.skill.simulation.SkillSimulation.Cue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static dev.tickstage.skill.core.CastResult.ACCEPTED;
import static org.junit.jupiter.api.Assertions.*;

class SimulationCuesTest {
    private final SkillSimulation sim = SkillSimulation.builtin(17, Map.of("mana", new ResourceDefinition(20, 20, 0)));
    private final UUID caster = sim.spawn("blue", 20, 0, 2, 0);
    private final UUID target = sim.spawn("red", 20, 2, 2, 0);
    private final Action.Fx visual = new Action.Fx("arc");

    @AfterEach void close() {
        sim.close();
        assertTrue(sim.errors().isEmpty());
    }

    private static Action.Zone zone(String key, AreaAnchor anchor, Action.Fx effect) {
        return new Action.Zone(new ZoneSpec(new AreaShape.Sphere(5), anchor, 4, true, 4, 2,
                List.of(), List.of(), List.of(), List.of(new Action.Heal(Formula.compile("1"), true)),
                key, AreaTarget.ENEMIES, effect, null, AreaQuery.Selection.DEFAULT));
    }

    @Test void entityAnchorsTurnWithTheirOwnerWhileGroundAnchorsKeepOriginalYaw() {
        var ground = new dev.tickstage.skill.core.geometry.GroundPoint(new UUID(1, 0), new Vec3(3, 0, 4), 40);
        sim.face(target, -1, 0, 0);
        var held = sim.startPreparationFx(visual, caster, target);
        var fixed = sim.pointFx(visual, caster, ground, true);
        sim.face(target, 0, 0, -1);
        sim.face(caster, -1, 0, 0);
        sim.stopPreparationFx(held);
        sim.stopPreparationFx(fixed);
        assertEquals(90f, sim.cues().getFirst().yaw());
        assertEquals(180f, Math.abs(sim.cues().get(2).yaw()));
        assertEquals(40f, sim.cues().get(1).yaw());
        assertEquals(40f, sim.cues().getLast().yaw());
    }

    @Test void chainRetainsLegacyHopOriginWhileCuesIdentifyTheCasterAndPositionAtImpact() {
        var second = sim.spawn("red", 20, 3, 2, 0);
        var skill = new Skill("bolt", "Bolt", 8, new Skill.Preparation(0, true, null, null), 0,
                List.of(new Action.Chain(2, 4, 1, List.of(visual))), java.util.Map.of(), Skill.Target.ENEMY, 0, 1);
        assertEquals(ACCEPTED, sim.engine().cast(caster, target, skill));
        var first = sim.cues();
        assertThrows(UnsupportedOperationException.class, first::clear);
        sim.move(second, 4, 2, 0);
        sim.advance(1);
        sim.move(target, 9, 2, 0);
        assertEquals(List.of(new Cue(0, "arc", 1, "play", caster, target, new Vec3(2, 2, 0))), first);
        assertEquals(List.of(first.getFirst(), new Cue(1, "arc", 2, "play", caster, second, new Vec3(4, 2, 0))), sim.cues());
        assertEquals(List.of(new SkillSimulation.Fx(0, "arc", caster, target),
                new SkillSimulation.Fx(1, "arc", target, second)), sim.effects());
    }

    @Test void sameEffectOnTwoZonesAndAChargeStopsOnlyByHandle() {
        var fields = new Skill("fields", "Fields", 8, new Skill.Preparation(0, true, null, null), 0,
                List.of(zone("one", AreaAnchor.TARGET, visual), zone("two", AreaAnchor.TARGET, visual)), java.util.Map.of(), Skill.Target.ENEMY, 0, 1);
        var charge = new Skill("charge", "Charge", 8, new Skill.Preparation(1, true, new Charge(1, 6, 2), visual),
                0, List.of(visual), Map.of(), Skill.Target.ENEMY, 0, 1);
        assertEquals(ACCEPTED, sim.engine().cast(caster, target, fields));
        assertEquals(ACCEPTED, sim.engine().cast(caster, target, charge));
        var origin = sim.position(target);
        sim.advance(2);
        sim.move(target, 3, 2, 0);
        var moved = sim.position(target);
        assertTrue(sim.engine().endZone(caster, "two", false));
        assertEquals(ACCEPTED, sim.engine().release(caster));
        sim.advance(2);
        assertEquals(List.of(
                new Cue(0, "arc", 1, "start", caster, target, origin),
                new Cue(0, "arc", 2, "start", caster, target, origin),
                new Cue(0, "arc", 3, "start", caster, target, origin),
                new Cue(2, "arc", 2, "stop", caster, target, moved),
                new Cue(2, "arc", 3, "stop", caster, target, moved),
                new Cue(2, "arc", 4, "play", caster, target, moved),
                new Cue(4, "arc", 1, "stop", caster, target, moved)), sim.cues());
        assertEquals(4, sim.effects().size());
    }

    @Test void groundPreparationAndZoneKeepTheSelectedPointAndLeaveOutBoundarySamples() {
        sim.projectileWorld().addObstacle(new Aabb(new Vec3(-10, -1, -10), new Vec3(10, 0, 10)));
        sim.face(caster, 2, -2, 0);
        var point = new Action.Fx("sign", Action.Fx.Anchor.POINT);
        var outline = new Action.Fx(Action.Fx.BOUNDARY, Action.Fx.Anchor.POINT);
        var field = new Skill("field", "Field", 8, new Skill.Preparation(2, true, null, point), 0,
                List.of(point, zone("field", AreaAnchor.POINT, point), zone("rim", AreaAnchor.POINT, outline)),
                Map.of(), Skill.Target.POINT, 0, 1);
        assertEquals(ACCEPTED, sim.engine().cast(caster, null, field));
        var ground = sim.pointEffects().getFirst().point().position();
        sim.move(caster, 1, 2, 0);
        sim.advance(6);
        assertEquals(List.of(
                new Cue(0, "sign", 1, "start", caster, null, ground),
                new Cue(2, "sign", 1, "stop", caster, null, ground),
                new Cue(2, "sign", 2, "play", caster, null, ground),
                new Cue(2, "sign", 3, "start", caster, null, ground),
                new Cue(6, "sign", 3, "stop", caster, null, ground)), sim.cues());
        assertEquals(3, sim.pointEffects().size());
        assertEquals(2, sim.boundaries().size());
        assertTrue(sim.effects().isEmpty());
    }

    @Test void disappearingAnchorStopsOtherActorsPreparationOnceBeforeTheirNextValidation() {
        var skill = new Skill("slow", "Slow", 8, new Skill.Preparation(5, true, null, visual), 0,
                List.of(visual), Map.of(), Skill.Target.ENEMY, 0, 1);
        assertEquals(ACCEPTED, sim.engine().cast(caster, target, skill));
        sim.advance(1);
        sim.move(target, 4, 2, 0);
        sim.damage(new DamageRequest(caster, target, "fatal", 20, "physical"));
        assertEquals(new Vec3(4, 2, 0), sim.position(target));
        assertEquals(new Cue(1, "arc", 1, "stop", caster, target, sim.position(target)), sim.cues().getLast());
        sim.remove(target);
        assertThrows(IllegalArgumentException.class, () -> sim.position(target));
        sim.advance(5);
        assertEquals(2, sim.cues().size());
    }

    @Test void interruptRemovalAndShutdownStopOnlyTheRemainingHandles() {
        var skill = new Skill("slow", "Slow", 8, new Skill.Preparation(5, true, null, visual), 0,
                List.of(visual), Map.of(), Skill.Target.ENEMY, 0, 1);
        var other = sim.spawn("blue", 20, 1, 2, 0);
        assertEquals(ACCEPTED, sim.engine().cast(caster, target, skill));
        assertEquals(ACCEPTED, sim.engine().cast(other, target, skill));
        sim.advance(1);
        assertTrue(sim.engine().interrupt(other));
        assertEquals(new Cue(1, "arc", 2, "stop", other, target, sim.position(target)), sim.cues().getLast());
        sim.advance(1);
        var last = sim.position(target);
        sim.remove(target);
        assertEquals(new Cue(2, "arc", 1, "stop", caster, target, last), sim.cues().getLast());
        var replacement = sim.spawn("red", 20, 3, 2, 0);
        assertEquals(ACCEPTED, sim.engine().cast(other, replacement, skill));
        sim.close();
        assertEquals(new Cue(2, "arc", 3, "stop", other, replacement, sim.position(replacement)), sim.cues().getLast());
        assertEquals(6, sim.cues().size());
    }

    @Test void seededBuiltinModeStillChargesResourcesAndAppliesMitigation() {
        sim.setAttribute(target, "magic_defense", 100);
        var skill = new Skill("bolt", "Bolt", 8, new Skill.Preparation(0, true, null, null), 0,
                List.of(new Action.Damage(Formula.compile("10"), "magic")), Map.of("mana", 7d), Skill.Target.ENEMY, 0, 1);
        assertEquals(ACCEPTED, sim.engine().cast(caster, target, skill));
        assertEquals(13, sim.engine().balance(caster, "mana"));
        assertEquals(15, sim.health(target));
    }
}
