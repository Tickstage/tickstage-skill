package dev.tickstage.skill.compiler;

import dev.tickstage.skill.core.geometry.AreaTarget;
import dev.tickstage.skill.core.geometry.AreaQuery;
import dev.tickstage.skill.core.geometry.AreaAnchor;
import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.geometry.AreaShape;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AreaCompilerTest {
    private final SkillCompiler compiler = new SkillCompiler();

    private Action.Area area(String fields) {
        var skill = compiler.compile("area.yml",
                "id: burst\nrelease: [{area: {" + fields + ", effects: [{fx: hit}]}}]");
        return assertInstanceOf(Action.Area.class, skill.release().getFirst());
    }

    @Test void compilesAllShapesAndDefaults() {
        assertEquals(new Action.Area(new AreaShape.Sphere(3), AreaAnchor.TARGET, 16, true, List.of(new Action.Fx("hit")), AreaTarget.ENEMIES, AreaQuery.Selection.DEFAULT),
                area("radius: 3"));
        assertEquals(new AreaShape.Sphere(64), area("shape: sphere, radius: 64, at: target").shape());
        assertEquals(new AreaShape.Cylinder(5, 2), area("shape: cylinder, radius: 5, height: 2").shape());
        assertEquals(new AreaShape.Sector(2.5, 4, 360), area("shape: sector, radius: 2.5, height: 4, angle: 360").shape());
        assertEquals(new AreaShape.Box(1, 2, 3), area("shape: box, width: 1, height: 2, depth: 3").shape());
        assertEquals(new AreaShape.Cone(8, 4), area("shape: cone, length: 8, radius: 4").shape());
        assertEquals(new Action.Area(new AreaShape.Capsule(8, 4), AreaAnchor.CASTER, 64, false, List.of(new Action.Fx("hit")), AreaTarget.ENEMIES, AreaQuery.Selection.DEFAULT),
                area("shape: capsule, length: 8, radius: 4, at: caster, limit: 64, target: enemies, sight: false"));
    }

    @Test void validatesShapeSpecificDimensionsAndOptions() {
        for (String fields : List.of("shape: ball", "radius: 1, height: 2", "radius: 0", "radius: 64.000000000000001",
                "shape: cylinder, radius: 2", "shape: cylinder, radius: 2, height: 1, angle: 30",
                "shape: box, width: 1, height: 2, depth: 3, radius: 1", "shape: box, width: 1, height: 2",
                "shape: sector, radius: 4, height: 2, angle: 0", "shape: sector, radius: 4, height: 2, angle: 360.1",
                "shape: cone, length: 2, radius: 3, angle: 30", "shape: capsule, length: 1, radius: 2, width: 4",
                "radius: 1, at: self", "radius: 2, target: caster", "radius: 1, limit: 0", "radius: 1, limit: 65",
                "radius: 1, sight: yes", "radius: 2, radius: 3")) {
            var error = assertThrows(IllegalArgumentException.class, () -> area(fields), fields);
            assertTrue(error.getMessage().contains("$.release[0].area."), error.getMessage());
        }
    }

    @Test void onlyAllowsTopLevelAreaAndImmediateEffects() {
        String area = "area: {radius: 2, effects: [{fx: hit}]}";
        for (String nested : List.of("repeat: {count: 2, interval: 1t, effects: [{" + area + "}]}",
                "projectile: {speed: 2, range: 2, onHit: [{" + area + "}]}",
                "chain: {maxTargets: 1, radius: 2, interval: 1t, effects: [{" + area + "}]}",
                "area: {radius: 1, effects: [{" + area + "}]}",
                "area: {radius: 1, effects: [{projectile: {speed: 2, range: 2, onHit: [{fx: hit}]}}]}",
                "area: {radius: 1, effects: [{delay: 1s}]}", "area: {radius: 1, effects: []}", "area: {radius: 1}")) {
            var error = assertThrows(IllegalArgumentException.class,
                    () -> compiler.compile("area.yml", "id: burst\nrelease: [{" + nested + "}]"), nested);
            assertTrue(error.getMessage().contains("$.release[0]."), error.getMessage());
        }
    }
}
