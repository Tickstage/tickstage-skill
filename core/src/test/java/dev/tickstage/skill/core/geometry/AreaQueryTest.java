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
        assertEquals(4, rays.size());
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
