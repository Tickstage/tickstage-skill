package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.projectile.Vec3;
import dev.tickstage.skill.paper.PaperEffects.Audience;
import dev.tickstage.skill.paper.PaperEffects.Budget;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static dev.tickstage.skill.paper.PaperEffects.RING_POINTS;
import static dev.tickstage.skill.paper.PaperEffects.ringOffset;
import static org.junit.jupiter.api.Assertions.*;

class PaperEffectsTest {
    private final UUID first = UUID.randomUUID(), second = UUID.randomUUID();

    @Test void clipsOnlyNearCameraStartsAndNeverOvershootsTarget() {
        var eye = new Vec3(0, 2, 0);
        var end = new Vec3(5, 2, 0);
        assertEquals(new Vec3(1, 2, 0), PaperEffects.visibleStart(eye, end, eye));
        var offset = new Vec3(-.36, 1.58, 0);
        assertEquals(1, PaperEffects.visibleStart(offset, end, eye).subtract(eye).length(), 1e-12);
        var nearTarget = new Vec3(.3, 2, 0);
        assertEquals(nearTarget, PaperEffects.visibleStart(eye, nearTarget, eye));
        assertEquals(eye, PaperEffects.visibleStart(eye, eye, eye));
        assertEquals(end, PaperEffects.visibleStart(end, eye, eye));
        assertEquals(offset, PaperEffects.visibleStart(offset, end, null));
    }

    @Test void rejectsTeleportSpansBeforeExpandingTheViewerQuery() {
        var origin = new Vec3(0, 1, 0);
        assertEquals(origin, PaperEffects.visibleStart(origin, new Vec3(64, 3, 0), null));
        assertNull(PaperEffects.visibleStart(origin, new Vec3(10000, 1, 0), origin));
        assertNull(PaperEffects.visibleStart(origin, new Vec3(60, 1, 60), null));
    }

    @Test void samplingUsesNearestPointOnFiniteSegmentIncludingStationaryTrails() {
        var start = new Vec3(0, 0, 0);
        var delta = new Vec3(64, 0, 0);
        assertEquals(1, PaperEffects.stride(start, delta, new Vec3(64, 16, 0)));
        assertEquals(2, PaperEffects.stride(start, delta, new Vec3(32, 32, 0)));
        assertEquals(4, PaperEffects.stride(start, delta, new Vec3(1, 0, 48)));
        assertEquals(0, PaperEffects.stride(start, delta, new Vec3(65, 0, 48)));
        assertEquals(0, PaperEffects.stride(start, delta, new Vec3(-49, 0, 0)));
        assertEquals(1, PaperEffects.stride(start, start, start));
        assertEquals(2, PaperEffects.stride(start, start, new Vec3(0, 18, 0)));
        assertEquals(1, PaperEffects.stride(delta, new Vec3(-64, 64, 0), new Vec3(32, 32, 0)));
    }

    @Test void oneRecipientGroupPerSampleIncludesEndpointsEvenForOddSteps() {
        var audience = new Audience<String>();
        audience.add("near", 1);
        audience.add("middle", 2);
        audience.add("far", 4);
        audience.add("limited", 8);
        audience.add("dropped", 0);
        assertEquals(List.of("near", "middle", "far", "limited"), audience.at(0, 7));
        assertSame(audience.at(0, 7), audience.at(7, 7));
        assertEquals(List.of("near"), audience.at(1, 7));
        assertEquals(List.of("near", "middle"), audience.at(2, 7));
        assertEquals(List.of("near", "middle", "far"), audience.at(4, 7));
        assertSame(audience.at(2, 7), audience.at(6, 7));
    }

    @Test void chargesEachRecipientAndSharesBudgetsBetweenLinesUntilTickChanges() {
        var budget = new Budget(10, 14);
        assertEquals(1, budget.reserve(7, first, 7, 1));  // 8
        assertEquals(8, budget.reserve(7, first, 8, 1));  // only endpoints
        assertEquals(0, budget.reserve(7, first, 1, 1));
        assertEquals(4, budget.reserve(7, second, 9, 1)); // 4 left on server
        assertEquals(0, budget.reserve(7, UUID.randomUUID(), 0, 1));
        assertEquals(7 + 2 + 6 + 1, budget.skipped());
        assertEquals(1, budget.reserve(8, first, 9, 1));
        assertEquals(2, budget.reserve(8, second, 6, 1));
        assertEquals(19, budget.skipped());
    }

    @Test void reservationMatchesActualRecipientsAcrossDensitiesAndBudgetLimits() {
        for (int steps = 0; steps <= 64; steps++) {
            for (int stride : new int[]{1, 2, 4}) {
                for (int limit = 0; limit <= 65; limit++) {
                    var budget = new Budget(limit, 100);
                    var audience = new Audience<UUID>();
                    audience.add(first, budget.reserve(0, first, steps, stride));
                    int count = 0;
                    for (int i = 0; i <= steps; i++) count += audience.at(i, steps).size();
                    assertTrue(count <= limit);
                    assertEquals(1 + Math.ceilDiv(steps, stride), count + budget.skipped());
                    if (count != 0) {
                        assertTrue(audience.at(0, steps).contains(first));
                        assertTrue(audience.at(steps, steps).contains(first));
                    }
                }
            }
        }
    }

    @Test void largeAudienceCannotExceedServerCapEvenAtLowDensity() {
        var budget = new Budget(100, 1000);
        var audience = new Audience<UUID>();
        for (int viewer = 0; viewer < 500; viewer++) {
            var id = UUID.randomUUID();
            audience.add(id, budget.reserve(1, id, 64, 4));
        }
        int sent = IntStream.rangeClosed(0, 64).map(i -> audience.at(i, 64).size()).sum();
        assertTrue(sent <= 1000);
        assertEquals(500 * 17, sent + budget.skipped());
    }

    @Test void ringsRemainClosedEvenlySpacedAndOutsideTheCameraAtEveryDensity() {
        for (int stride : new int[]{1, 2, 4}) {
            double step = 2 * 1.15 * Math.sin(Math.PI * stride / RING_POINTS);
            for (int i = 0; i < RING_POINTS; i += stride) {
                var point = ringOffset(i);
                var next = ringOffset((i + stride) % RING_POINTS);
                assertEquals(step, next.subtract(point).length(), 1e-12);
                assertEquals(1.15, Math.hypot(point.x(), point.z()), 1e-12);
                assertEquals(0.6, point.y());
                assertTrue(point.subtract(new Vec3(0, 1.62, 0)).length() > 1);
            }
        }
    }

    @Test void sampledBoundariesPreserveCircleRadiusAndAllFourRectangleCorners() {
        for (int stride : new int[]{1, 2, 4}) {
            var corners = new java.util.HashSet<Vec3>();
            for (int i = 0; i < RING_POINTS; i += stride) {
                Vec3 circle = PaperEffects.boundaryUnit(false, i).multiply(3);
                assertEquals(3, circle.length(), 1e-10);
                Vec3 rectangle = PaperEffects.boundaryUnit(true, i);
                double x = Math.abs(rectangle.x()), z = Math.abs(rectangle.z());
                assertEquals(1, Math.max(x, z));
                if (x == 1 && z == 1) corners.add(rectangle);
            }
            assertEquals(4, corners.size());
        }
    }

    @Test void samplingDensityUsesTheClosestPointOfTheRimIncludingBoxCorners() {
        assertEquals(1, PaperEffects.boundaryStride(60, 0, 0, false, 64, 64));
        assertEquals(0, PaperEffects.boundaryStride(0, 0, 0, false, 64, 64));
        assertEquals(2, PaperEffects.boundaryStride(0, 0, 0, true, 30, 20));
        assertEquals(1, PaperEffects.boundaryStride(29, 1, 25, true, 30, 20));
        assertEquals(4, PaperEffects.boundaryStride(54, 0, 52, true, 30, 20));
        assertEquals(0, PaperEffects.boundaryStride(54, 30, 52, true, 30, 20));
    }

    @Test void ringDistanceThresholdsIncludeTheBoundaryAndExcludeFartherViewers() {
        assertEquals(1, PaperEffects.distanceStride(0));
        assertEquals(1, PaperEffects.distanceStride(16 * 16));
        assertEquals(2, PaperEffects.distanceStride(Math.nextUp(16d * 16)));
        assertEquals(2, PaperEffects.distanceStride(32 * 32));
        assertEquals(4, PaperEffects.distanceStride(Math.nextUp(32d * 32)));
        assertEquals(4, PaperEffects.distanceStride(48 * 48));
        assertEquals(0, PaperEffects.distanceStride(Math.nextUp(48d * 48)));
    }

    @Test void ringBudgetsMatchActualRecipientsAndNeverLeaveOnlyEndpoints() {
        for (int stride : new int[]{1, 2, 4}) {
            for (int limit = 0; limit <= RING_POINTS + 1; limit++) {
                var budget = new Budget(limit, 100);
                var audience = new Audience<UUID>();
                audience.add(first, budget.reserveRing(1, first, stride));
                int count = IntStream.range(0, RING_POINTS).map(i -> audience.sampleAt(i).size()).sum();
                int expected = Math.min(RING_POINTS / stride, Integer.highestOneBit(limit));
                if (expected < 8) expected = 0;
                assertEquals(expected, count);
                assertEquals(RING_POINTS / stride, count + budget.skipped());
                for (int i = 0; i < RING_POINTS; i++)
                    assertEquals(count > 0 && i % (RING_POINTS / count) == 0, audience.sampleAt(i).contains(first));
            }
        }
    }

    @Test void ringsAndLinesShareBothCapsAndDroppedRingsSpendNothing() {
        var budget = new Budget(20, 27);
        assertEquals(1, budget.reserve(1, first, 3, 1)); // 4 spent
        assertEquals(2, budget.reserveRing(1, first, 1)); // 16, personal limit reached
        assertEquals(0, budget.reserve(1, first, 0, 1));
        assertEquals(0, budget.reserveRing(1, second, 4)); // 7 server slots left
        assertEquals(1, budget.reserve(1, second, 6, 1));
        assertEquals(0, budget.reserve(1, second, 0, 1));
        assertEquals(16 + 1 + 8 + 1, budget.skipped());
        assertEquals(2, budget.reserveRing(2, first, 2));
        assertEquals(4, budget.reserveRing(2, second, 2));
        assertEquals(16 + 1 + 8 + 1 + 8, budget.skipped());
    }

    @Test void zeroDisablesDispatchAndNegativeLimitsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new Budget(-1, 1));
        assertThrows(IllegalArgumentException.class, () -> new Budget(1, -1));
        for (var effects : List.of(new PaperEffects(null, 0, 1), new PaperEffects(null, 1, 0))) {
            effects.guardRing(first);
            effects.lightning(first, second);
            effects.trail(first, new Vec3(1, 2, 3), new Vec3(4, 5, 6));
            assertEquals(0, effects.sent());
            assertEquals(0, effects.skipped());
        }
    }
}
