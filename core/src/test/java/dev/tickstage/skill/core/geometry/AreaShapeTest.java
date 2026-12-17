package dev.tickstage.skill.core.geometry;

import dev.tickstage.skill.core.geometry.AreaShape.*;
import dev.tickstage.skill.core.projectile.Aabb;
import dev.tickstage.skill.core.projectile.Vec3;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AreaShapeTest {
    private static final Vec3 ZERO = new Vec3(0, 0, 0);
    private static final Vec3 UP = new Vec3(0, 5, 0);
    private static final Vec3 EAST = new Vec3(2, 0, 0);

    @Test
    void sphereAndCylinderUseDifferentVerticalDistances() {
        Vec3 center = new Vec3(10, 3, 7);
        var sphere = new Sphere(5);
        var cylinder = new Cylinder(5, 2);
        assertTrue(sphere.contains(center, null, new Vec3(13, 7, 7)));
        assertFalse(cylinder.contains(center, null, new Vec3(13, 7, 7)));
        assertTrue(cylinder.contains(center, null, new Vec3(13, 2, 11)));
        assertFalse(sphere.contains(center, null, new Vec3(13, 2, 11)));
        assertFalse(cylinder.contains(center, ZERO, new Vec3(10, 4.001, 7)));
        assertEquals(new Aabb(new Vec3(5, 2, 2), new Vec3(15, 4, 12)), cylinder.bounds(center, null));
    }

    @Test
    void sectorUsesHorizontalFullAngleAndIncludesBothRaysAndCentralAxis() {
        var sector = new Sector(5, 4, 90);
        Vec3 tilted = new Vec3(1, -500, 0);
        assertTrue(sector.contains(ZERO, tilted, new Vec3(0, 2, 0)));
        assertTrue(sector.contains(ZERO, tilted, new Vec3(3, -2, 3)));
        assertTrue(sector.contains(ZERO, tilted, new Vec3(3, 0, -3)));
        assertFalse(sector.contains(ZERO, tilted, new Vec3(3, 0, -3.001)));
        assertFalse(sector.contains(ZERO, tilted, new Vec3(4, 0, 4)));
        assertFalse(sector.contains(ZERO, tilted, new Vec3(1, 2.01, 0)));
        assertTrue(new Sector(5, 2, 270).contains(ZERO, EAST, new Vec3(-1, 0, 1)));
        assertFalse(new Sector(5, 2, 270).contains(ZERO, EAST, EAST.multiply(-1)));
        assertTrue(new Sector(5, 2, 360).contains(ZERO, null, EAST.multiply(-1)));
    }

    @Test
    void requiredDirectionNeverSilentlyFallsBackToAnotherAxis() {
        for (AreaShape shape : List.of(new Sector(5, 2, 90), new Cone(3, 2), new Capsule(3, 2))) {
            assertFalse(shape.contains(ZERO, null, ZERO));
            assertFalse(shape.contains(ZERO, ZERO, ZERO));
            assertEquals(new Aabb(ZERO, ZERO), shape.bounds(ZERO, null));
        }
        assertFalse(new Sector(5, 2, 90).contains(ZERO, UP, EAST));
    }

    @Test
    void boxUsesCenteredFullExtents() {
        var box = new Box(2, 4, 6);
        assertTrue(box.contains(ZERO, null, new Vec3(-1, 2, 3)));
        assertFalse(box.contains(ZERO, EAST, new Vec3(1.01, 0, 0)));
        assertFalse(box.contains(ZERO, EAST, new Vec3(0, -2.01, 0)));
        assertFalse(box.contains(ZERO, EAST, new Vec3(0, 0, 3.01)));
    }

    @Test
    void verticalConeHasFlatEndAndCapsuleHasTwoRoundEnds() {
        var cone = new Cone(4, 2);
        var capsule = new Capsule(4, 2);
        assertTrue(cone.contains(ZERO, UP, ZERO));
        assertTrue(cone.contains(ZERO, UP, new Vec3(1, 2, 0)));
        assertTrue(cone.contains(ZERO, UP, new Vec3(2, 4, 0)));
        assertFalse(cone.contains(ZERO, UP, new Vec3(1.01, 2, 0)));
        assertFalse(cone.contains(ZERO, UP, UP));
        assertFalse(cone.contains(ZERO, UP, new Vec3(0, -1, 0)));
        assertTrue(capsule.contains(ZERO, UP, new Vec3(0, 6, 0)));
        assertTrue(capsule.contains(ZERO, UP, new Vec3(0, -2, 0)));
        assertTrue(capsule.contains(ZERO, UP, new Vec3(2, 2, 0)));
        assertFalse(capsule.contains(ZERO, UP, new Vec3(2, 5, 0)));
    }

    @Test
    void obliqueEndCapAcceptsTheComputedBoundary() {
        var capsule = new Capsule(4, 1);
        for (int x = 1; x <= 32; x++) {
            Vec3 direction = new Vec3(x, 1, 1);
            Vec3 end = direction.normalize().multiply(5);
            assertTrue(capsule.contains(ZERO, direction, end));
            assertFalse(capsule.contains(ZERO, direction, end.multiply(1.000001)));
        }
    }

    @Test
    void coarseBoundsCoverEverySampleInsideTranslatedVolumes() {
        Vec3 origin = new Vec3(101, -37, 42);
        Vec3 direction = new Vec3(-2, 2, -1);
        for (AreaShape shape : List.of(new Sphere(3), new Cylinder(4, 2), new Sector(4, 2, 135),
                new Box(2, 4, 6), new Cone(6, 2), new Capsule(6, 2))) {
            Aabb box = shape.bounds(origin, direction);
            int count = 0;
            for (int x = -8; x <= 8; x++) for (int y = -8; y <= 8; y++) for (int z = -8; z <= 8; z++) {
                Vec3 p = origin.add(new Vec3(x, y, z));
                if (!shape.contains(origin, direction, p)) continue;
                count++;
                assertTrue(box.intersect(p, p).isPresent(), () -> shape + " missed " + p);
            }
            assertTrue(count > 1);
        }
    }

    @Test
    void dimensionsMustBeFinitePositiveAndWithinRange() {
        for (double bad : new double[]{0, -1, 65, Double.NaN, Double.POSITIVE_INFINITY}) {
            assertThrows(IllegalArgumentException.class, () -> new Sphere(bad));
            assertThrows(IllegalArgumentException.class, () -> new Cylinder(1, bad));
            assertThrows(IllegalArgumentException.class, () -> new Box(1, bad, 1));
            assertThrows(IllegalArgumentException.class, () -> new Cone(bad, 1));
            assertThrows(IllegalArgumentException.class, () -> new Capsule(1, bad));
        }
        for (double angle : new double[]{0, -1, 361, Double.NaN, Double.POSITIVE_INFINITY})
            assertThrows(IllegalArgumentException.class, () -> new Sector(2, 3, angle));
    }
}
