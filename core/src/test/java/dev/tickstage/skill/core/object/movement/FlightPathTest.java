package dev.tickstage.skill.core.object.movement;

import dev.tickstage.skill.core.projectile.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FlightPathTest {
    private static final Vec3 ZERO = new Vec3(0, 0, 0);
    private static final MotionSpec SPEC = new MotionSpec(3, 1, 6, .75, 28, .2, 4, 1);

    @Test void collisionMayClipTheSegmentAndPreviewDoesNotCommit() {
        var path = new FlightPath(SPEC, 0, 12, ZERO);
        var start = path.position();
        Vec3 target = new Vec3(7, 1, 0);
        var first = path.next("seek", ZERO, target, 1, 1);
        assertEquals(new Vec3(3.75, 1, 0), first);
        assertEquals(first, path.next("seek", ZERO, target, 1, 1));
        assertEquals(start, path.position());
        path.commit(new Vec3(3.25, 1, 0));
        assertEquals(new Vec3(4, 1, 0), path.next("seek", ZERO, target, 2, 2));
    }

    @Test void movingAnchorAndFormationNeverTeleport() {
        var path = new FlightPath(SPEC, 5, 12, ZERO);
        assertTrue(path.arrived(ZERO, 0));
        Vec3 center = new Vec3(10, 1, -5);
        for (int i = 1; i <= 40; i++) {
            var next = path.next(i < 10 ? "orbit" : "formation", center, null, i, i);
            assertTrue(next.subtract(path.position()).length() <= SPEC.speed() + 1e-12);
            path.commit(next);
        }
        assertEquals(ObjectMotion.formation(center, new Vec3(0, 0, 1), 5, 12, 6d / 11, 1), path.position());
    }

    @Test void returnInterceptsEvenWhenTheSlotTravelsFasterThanTheObject() {
        for (var spec : new MotionSpec[]{SPEC, new MotionSpec(12, 0, 90, .05, 48, 0, 0, 0),
                new MotionSpec(3.25, -2, -55.2, .125, 1, .1, 2, 1)}) {
            for (int slot = 0; slot < 12; slot++) {
                var path = new FlightPath(spec, slot, 12, ZERO);
                path.commit(new Vec3(26, 5, 23));
                for (int i = 1; i <= 3000; i++) {
                    Vec3 center = new Vec3(Math.min(i, 20) * .05, 1, 2);
                    Vec3 next = path.next("return", center, null, i + 30, i);
                    assertTrue(next.subtract(path.position()).length() <= spec.speed() + 1e-12);
                    path.commit(next);
                    if (path.arrived(center, i + 30)) break;
                    if (i == 3000) fail("Missed slot " + slot + " for " + spec);
                }
            }
        }
    }

    @Test void finiteParametersAndBoundaryValues() {
        assertDoesNotThrow(() -> new MotionSpec(.1, -8, -90, .05, 1, 0, 0, 0));
        assertDoesNotThrow(() -> new MotionSpec(12, 8, 90, 4, 48, 1, 10000, 20));
        assertThrows(IllegalArgumentException.class, () -> new MotionSpec(0, 0, 0, 1, 1, 0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new MotionSpec(1, 0, 0, Double.NaN, 1, 0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new MotionSpec(1, 0, 0, 1, 1, 0, 0, 21));
    }
}
