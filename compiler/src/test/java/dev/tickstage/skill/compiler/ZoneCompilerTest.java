package dev.tickstage.skill.compiler;

import dev.tickstage.skill.core.geometry.AreaTarget;
import dev.tickstage.skill.core.geometry.AreaQuery;
import dev.tickstage.skill.core.geometry.AreaAnchor;
import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.geometry.AreaShape;
import dev.tickstage.skill.core.zone.ZoneSpec;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ZoneCompilerTest {
    private final SkillCompiler compiler = new SkillCompiler();

    private ZoneSpec zone(String fields) {
        var skill = compiler.compile("ward.yml", "id: ward\nrelease: [{zone: {" + fields + "}}]");
        return assertInstanceOf(Action.Zone.class, skill.release().getFirst()).spec();
    }

    @Test void defaultsAndIndependentHandlers() {
        var spec = zone("radius: 4, duration: 6s, interval: 1s, onPulse: [{fx: pulse}]");
        assertEquals(new ZoneSpec(new AreaShape.Sphere(4), AreaAnchor.CASTER, 16, true, 120, 20,
                List.of(), List.of(new Action.Fx("pulse")), List.of(), List.of(),
                null, AreaTarget.ENEMIES, null, null, AreaQuery.Selection.DEFAULT), spec);
        var cylinder = zone("shape: cylinder, height: 2, radius: 4, at: target, limit: 1, sight: false, "
                + "duration: 60m, interval: 60m, onEnter: [{fx: enter}], onExit: [{fx: exit}], "
                + "onPulse: [{fx: pulse}], onExpire: [{fx: expire}]");
        assertEquals(new ZoneSpec(new AreaShape.Cylinder(4, 2), AreaAnchor.TARGET, 1, false, 72000, 72000,
                List.of(new Action.Fx("enter")), List.of(new Action.Fx("pulse")), List.of(new Action.Fx("exit")), List.of(new Action.Fx("expire")),
                null, AreaTarget.ENEMIES, null, null, AreaQuery.Selection.DEFAULT), cylinder);
        var box = zone("shape: box, width: 1, height: 2, depth: 3, duration: 1t, interval: 1t, "
                + "at: caster, limit: 64, onExpire: [{if: 'caster.attack > 0', then: [{heal: 1}]}]");
        assertEquals(new AreaShape.Box(1, 2, 3), box.shape());
        assertInstanceOf(Action.Branch.class, box.onExpire().getFirst());
    }

    @Test void zoneFxInheritsTheAnchorAndOnlyStudioFilesResolveAssets() {
        String fields = "radius: 3, duration: 2s, interval: 1s, onPulse: [{damage: 2}]";
        assertNull(zone(fields).fx());
        var boundary = zone(fields + ", fx: tickstage:boundary");
        assertEquals(new Action.Fx(Action.Fx.BOUNDARY, Action.Fx.Anchor.CASTER), boundary.fx());
        Action.Fx.Asset studio = () -> "halo";
        var linked = new SkillCompiler(Map.of(), id -> {
            assertEquals("halo", id);
            return studio;
        });
        for (var anchor : List.of("caster", "target", "point")) {
            var target = anchor.equals("point") ? "target: point\n" : "";
            var head = "id: ring\n" + target + "release: [{zone: {" + fields + ", at: " + anchor + ", fx: ";
            var skill = linked.compile("ring.yml", head + "halo}}]");
            var effect = ((Action.Zone) skill.release().getFirst()).spec().fx();
            assertSame(studio, effect.asset());
            assertEquals(Action.Fx.Anchor.valueOf(anchor.toUpperCase(java.util.Locale.ROOT)), effect.at());
            var builtin = linked.compile("ring.yml", head + "tickstage:boundary}}]");
            var ring = ((Action.Zone) builtin.release().getFirst()).spec().fx();
            assertEquals(effect.at(), ring.at());
            assertNull(ring.asset());
            SkillValidation.effectsOnly(id -> fail("builtin looked up in effects")).check("ring.yml", builtin);
        }
    }

    @Test void zoneVisualRequiresAStringAndDoesNotReplaceHandlers() {
        String fields = "radius: 3, duration: 2s, interval: 1s, fx: ";
        for (String fx : List.of("lightning_arc", "tickstage:guard_ring", "{id: halo}", "false", "null",
                "''", "[]", "4", "Bad", "halo, fx: another")) {
            var error = assertThrows(IllegalArgumentException.class, () -> zone(fields + fx + ", onExit: [{heal: 1}]"));
            assertTrue(error.getMessage().contains("$.release[0].zone.fx:"), error.getMessage());
        }
        var missing = assertThrows(IllegalArgumentException.class, () -> zone(fields + "tickstage:boundary"));
        assertTrue(missing.getMessage().contains("expected at least one"), missing.getMessage());
    }

    @Test void boundaryCannotBeUsedAsOrdinaryFxEvenInsideZoneHandlers() {
        for (var yaml : List.of("release: [{fx: tickstage:boundary}]",
                "release: [{fx: {id: tickstage:boundary, at: caster}}]",
                "cast: {duration: 1t, fx: tickstage:boundary}\nrelease: [{heal: 1}]",
                "release: [{zone: {duration: 1t, interval: 1t, radius: 3, onEnter: [{fx: tickstage:boundary}]}}]")) {
            var error = assertThrows(IllegalArgumentException.class, () -> compiler.compile("ring.yml", "id: ring\n" + yaml));
            assertTrue(error.getMessage().contains("only allowed in zone.fx"), error.getMessage());
        }
    }

    @Test void rejectsUnsupportedShapesAndFields() {
        String events = ", duration: 1s, interval: 1s, onEnter: [{damage: 1}]";
        for (var fields : List.of("radius: 0", "radius: 65", "radius: 1, width: 1", "shape: cylinder, radius: 2",
                "shape: box, height: 2, depth: 2", "shape: box, width: 1, height: 2, depth: 3, radius: 1",
                "shape: cone, radius: 1", "shape: sector, radius: 1, height: 2", "shape: capsule, radius: 1",
                "radius: 1, angle: 90", "radius: 1, length: 2", "radius: 1, at: world", "radius: 1, target: self",
                "radius: 1, limit: 0", "radius: 1, limit: 65", "radius: 1, sight: yes", "radius: 1, effects: []")) {
            var error = assertThrows(IllegalArgumentException.class, () -> zone(fields + events), fields);
            assertTrue(error.getMessage().contains("$.release[0].zone."), error.getMessage());
        }
    }

    @Test void requiresValidTimingAndAtLeastOneNonemptyHandler() {
        for (var fields : List.of("duration: 1t", "interval: 1t", "duration: 0t, interval: 1t",
                "duration: 1s, interval: 0t", "duration: 60m, interval: 72001t", "duration: 72001t, interval: 1s")) {
            var error = assertThrows(IllegalArgumentException.class,
                    () -> zone("radius: 2, onExit: [{fx: exit}], " + fields), fields);
            assertTrue(error.getMessage().contains("$.release[0].zone."), error.getMessage());
        }
        String base = "radius: 1, duration: 1s, interval: 1s";
        assertThrows(IllegalArgumentException.class, () -> zone(base));
        for (var event : List.of("onEnter", "onPulse", "onExit", "onExpire")) {
            for (var effects : List.of("[]", "[{delay: 1t}]", "[{projectile: {}}]", "[{area: {}}]", "[{zone: {}}]")) {
                var error = assertThrows(IllegalArgumentException.class, () -> zone(base + ", " + event + ": " + effects));
                assertTrue(error.getMessage().contains("$.release[0].zone." + event), error.getMessage());
            }
        }
    }

    @Test void zonesCanOnlyBeReleasedDirectly() {
        String nested = "[{zone: {radius: 1, duration: 1t, interval: 1t, onEnter: [{damage: 1}]}}]";
        for (String action : List.of("timeline: [{at: 0t, effects: " + nested + "}]",
                "repeat: {count: 1, interval: 1t, effects: " + nested + "}", "if: 'true', then: " + nested)) {
            var error = assertThrows(IllegalArgumentException.class,
                    () -> compiler.compile("ward.yml", "id: ward\nrelease: [{" + action + "}]"));
            assertTrue(error.getMessage().contains("[0].zone: unknown field"), error.getMessage());
        }
    }
}
