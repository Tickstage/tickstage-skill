package dev.tickstage.skill.core.geometry;

import dev.tickstage.skill.core.projectile.Vec3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AreaQueryTest {
    private static final Vec3 ZERO = new Vec3(0, 0, 0);
    private static final AreaShape SHAPE = new AreaShape.Sphere(8);

    @Test void lowestHealthChoosesVisibleCandidatesAcrossMultipleBatches() {
        var ranked = new AreaQuery.Nearest(ZERO, null, SHAPE, 2, (from, to) -> to.y() >= 0,
                AreaQuery.Sort.LOWEST_HEALTH);
        for (int i = 1; i <= 512; i++) ranked.offer(new UUID(0, i), new Vec3(1, 0, 0), .8);
        ranked.offer(new UUID(0, 513), new Vec3(2, -1, 0), .05);
        ranked.offer(new UUID(0, 514), new Vec3(7, 0, 0), .25);
        ranked.offer(new UUID(0, 515), new Vec3(4, 0, 0), .25);
        assertEquals(List.of(new UUID(0, 515), new UUID(0, 514)), ranked.result());
    }

    @Test
    void nearestDeduplicatesBreaksTiesAndSkipsUnnecessaryVisibilityChecks() {
        var rays = new ArrayList<Vec3>();
        var nearest = new AreaQuery.Nearest(ZERO, null, SHAPE, 2, (from, to) -> {
            rays.add(to);
            return to.y() == 0;
        });
        UUID a = new UUID(0, 1), b = new UUID(0, 2), c = new UUID(0, 3);
        nearest.offer(c, new Vec3(2, 0, 0));
        nearest.offer(b, new Vec3(1, 0, 0));
        nearest.offer(b, new Vec3(1, 0, 0));
        nearest.offer(new UUID(0, 4), new Vec3(4, 0, 0));
        nearest.offer(new UUID(0, 5), new Vec3(0, 1, 0));
        nearest.offer(a, new Vec3(-1, 0, 0));
        assertEquals(List.of(a, b), nearest.result());
        assertEquals(List.of(new Vec3(-1, 0, 0), new Vec3(1, 0, 0)), rays);
    }

    @Test void blockedCandidatesDoNotHideFartherVisibleTargets() {
        var rays = new ArrayList<Vec3>();
        var nearest = new AreaQuery.Nearest(ZERO, null, SHAPE, 2, (from, to) -> {
            rays.add(to);
            return to.x() > 1;
        });
        for (int i = 8; i > 0; i--) nearest.offer(new UUID(0, i), new Vec3(i, 0, 0));
        var result = List.of(new UUID(0, 2), new UUID(0, 3));
        assertEquals(result, nearest.result());
        assertEquals(result, nearest.result());
        assertEquals(3, rays.size());
    }

    @Test void batchBoundariesAndOcclusionMatchAFullVisibleSort() {
        record Point(UUID id, Vec3 position, double distance) {}
        var rng = new java.util.Random(434);
        for (int count : new int[]{1, 255, 256, 257, 1500}) {
            var points = new ArrayList<Point>();
            for (int i = 0; i < count; i++) {
                var pos = new Vec3(rng.nextInt(-8, 9), rng.nextInt(-2, 3), rng.nextInt(-8, 9));
                points.add(new Point(new UUID(0, i), pos, pos.dot(pos)));
            }
            for (int limit : new int[]{1, 8, 64}) {
                var query = new AreaQuery.Nearest(ZERO, null, SHAPE, limit, (a, b) -> b.y() > 0);
                points.forEach(point -> query.offer(point.id(), point.position()));
                assertEquals(points.stream().filter(p -> p.distance() <= 64 && p.position().y() > 0)
                        .sorted(java.util.Comparator.comparingDouble(Point::distance).thenComparing(Point::id))
                        .limit(limit).map(Point::id).toList(), query.result());
            }
        }
    }

    @Test void denseReversedInputRetainsGlobalNearestAcrossVisibilityBatches() {
        var rays = new ArrayList<Vec3>();
        var nearest = new AreaQuery.Nearest(ZERO, null, SHAPE, 8, (from, to) -> {
            rays.add(to);
            return true;
        });
        for (int i = 500; i > 0; i--) nearest.offer(new UUID(0, i), new Vec3(i / 100.0, 0, 0));
        var result = nearest.result();
        for (int i = 0; i < 8; i++) assertEquals(new UUID(0, i + 1), result.get(i));
        assertEquals(16, rays.size());
    }

    @Test
    void limitIsBoundedAndResultsAreStableAcrossReverseInput() {
        for (int limit : new int[]{0, -1, 65})
            assertThrows(IllegalArgumentException.class, () -> new AreaQuery.Nearest(ZERO, null, SHAPE, limit, null));
        var nearest = new AreaQuery.Nearest(ZERO, null, SHAPE, 64, null);
        for (int i = 100; i > 0; i--) nearest.offer(new UUID(0, i), ZERO);
        var ids = nearest.result();
        assertEquals(64, ids.size());
        for (int i = 0; i < ids.size(); i++) assertEquals(new UUID(0, i + 1), ids.get(i));
    }
}
