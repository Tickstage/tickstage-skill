package dev.tickstage.skill.core.object.movement;

import dev.tickstage.skill.core.projectile.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ObjectMotionTest {
    private static final Vec3 ZERO = new Vec3(0, 0, 0);
    private static final Vec3 X = new Vec3(1, 0, 0);
    private static final Vec3 Y = new Vec3(0, 1, 0);
    private static final Vec3 Z = new Vec3(0, 0, 1);
    private static final double EPSILON = 1e-10;

    private static void near(Vec3 expected, Vec3 actual) {
        assertEquals(0, expected.subtract(actual).length(), EPSILON);
    }

    @Test void movingRingPreservesSpacingAndPhaseAfterThousandsOfTicks() {
        for (int age : new int[]{0, 1, 19, 72000}) {
            Vec3 center = new Vec3(age * .5, 2, -age * .25);
            Vec3 sum = ZERO;
            for (int slot = 0; slot < 12; slot++) {
                Vec3 p = ObjectMotion.orbit(center, slot, 12, age, 4, 1, 6);
                near(p, ObjectMotion.orbit(center, slot, 12, age + 60, 4, 1, 6));
                Vec3 radial = p.subtract(center).subtract(Y);
                assertEquals(4, radial.length(), EPSILON);
                sum = sum.add(radial);
            }
            near(ZERO, sum);
        }
        near(Z.multiply(-3), ObjectMotion.orbit(ZERO, 0, 1, 1, 3, 0, -90));
    }

    @Test void formationIsSymmetricAndStableAtVerticalAim() {
        near(Z.multiply(-1.5), ObjectMotion.formation(ZERO, X, 0, 4, 1, 0));
        near(Z.multiply(1.5), ObjectMotion.formation(ZERO, X, 3, 4, 1, 0));
        near(X.multiply(-1), ObjectMotion.formation(ZERO, Y, 2, 3, 1, 0));
        near(Y, ObjectMotion.formation(ZERO, Z, 0, 1, 1, 1));
    }

    @Test void cubicEndpointsAndSpiralContraction() {
        assertEquals(X, ObjectMotion.bezier(X, Y, Z, ZERO, 0));
        assertEquals(ZERO, ObjectMotion.bezier(X, Y, Z, ZERO, 1));
        near(new Vec3(.125, .375, .375), ObjectMotion.bezier(X, Y, Z, ZERO, .5));
        near(new Vec3(0, 3, 2), ObjectMotion.spiral(ZERO, 0, 1, 1, 3, 1, 90, -1, 2));
        near(new Vec3(0, 9, 0), ObjectMotion.spiral(ZERO, 0, 1, 4, 3, 1, 90, -1, 2));
    }

    @Test void turningUsesPreviousDisplacementWithoutSnappingAcrossTheTurnCone() {
        near(X, ObjectMotion.seek(ZERO, X, X.multiply(-.01), 1, 0));
        near(X.multiply(-.01), ObjectMotion.seek(ZERO, X, X.multiply(-.01), 1, 180));
        near(Y, ObjectMotion.seek(ZERO, ZERO, Y, 5, 0));
        near(ZERO, ObjectMotion.seek(ZERO, X, ZERO, 5, 20));
        for (var dir : new Vec3[]{X, Y, Z, new Vec3(3, 4, 5)}) {
            Vec3 next = ObjectMotion.seek(ZERO, dir, dir.multiply(-1), 2, 60);
            assertEquals(2, next.length(), EPSILON);
            assertEquals(.5, next.normalize().dot(dir.normalize()), EPSILON);
            assertEquals(next, ObjectMotion.seek(ZERO, dir, dir.multiply(-1), 2, 60));
        }
    }

    @Test void accelerationBrakesToDesiredSpeedAndRecallStopsAtTheTarget() {
        assertEquals(.75, ObjectMotion.accelerate(.5, 1, .25));
        assertEquals(1, ObjectMotion.accelerate(.75, 1, .5));
        assertEquals(.25, ObjectMotion.accelerate(.75, .25, 1));
        assertEquals(0, ObjectMotion.accelerate(.1, 0, .2));
        near(X, ObjectMotion.recall(ZERO, X, 4));
        near(X, ObjectMotion.recall(ZERO, X.multiply(20), 1));
        near(X, ObjectMotion.recall(X, X, 1));
    }

    @Test void invalidParametersAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> ObjectMotion.orbit(X, 1, 1, 0, 2, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> ObjectMotion.orbit(X, 0, 1, -1, 2, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> ObjectMotion.bezier(X, X, X, X, Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> ObjectMotion.recall(X, X, -1));
        assertThrows(IllegalArgumentException.class, () -> ObjectMotion.accelerate(0, 1, Double.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class, () -> ObjectMotion.seek(X, X, Z, 1, 181));
    }
}
