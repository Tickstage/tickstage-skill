package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.projectile.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PaperAreasTest {
    @Test
    void missingIntermediateChunkBlocksRaysInEitherDirection() {
        Vec3 start = new Vec3(-17, 70, 1), end = new Vec3(1, 53, 1);
        assertFalse(PaperAreas.loadedPath(start, end, (x, z) -> x != -1));
        assertFalse(PaperAreas.loadedPath(end, start, (x, z) -> x != -1));
        assertTrue(PaperAreas.loadedPath(start, end, (x, z) -> z == 0 && x >= -2 && x <= 0));
    }

    @Test
    void unrelatedUnloadedCornersDoNotSuppressDiagonalSight() {
        Vec3 start = new Vec3(1, 4, 1), end = new Vec3(45, 7, 45);
        assertTrue(PaperAreas.loadedPath(start, end, (x, z) -> x != 0 || z != 2));
        assertFalse(PaperAreas.loadedPath(start, end, (x, z) -> x != 1 || z != 1));
        assertFalse(PaperAreas.loadedPath(start, new Vec3(16, 4, 1), (x, z) -> x == 0));
    }
}
