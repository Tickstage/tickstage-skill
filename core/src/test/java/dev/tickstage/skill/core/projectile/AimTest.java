package dev.tickstage.skill.core.projectile;

import org.junit.jupiter.api.Test;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AimTest {
    private static final Vec3 ZERO = new Vec3(0, 0, 0);

    @Test void offsetsUseTheCastersLocalFrameAndPreserveLength() {
        for (var facing : List.of(new Vec3(0, 0, 3), new Vec3(3, 2, 1), new Vec3(0, 1, 0),
                new Vec3(0, -1, 0), new Vec3(-2, -3, 0))) {
            var aim = new Aim(ZERO, facing);
            assertSame(aim.direction(), aim.offset(0, 0));
            assertEquals(0, aim.direction().dot(aim.offset(90, 0)), 1e-12);
            assertEquals(0, aim.direction().dot(aim.offset(0, 90)), 1e-12);
            assertEquals(-1, aim.direction().dot(aim.offset(180, 0)), 1e-12);
            assertEquals(1, aim.offset(-22.5, 11.25).length(), 1e-12);
        }
        var south = new Aim(ZERO, new Vec3(0, 0, 1));
        assertEquals(-1, south.offset(90, 0).x(), 1e-12);
        assertEquals(-1, south.offset(0, 90).y(), 1e-12);
        assertThrows(IllegalArgumentException.class, () -> new Aim(ZERO, ZERO));
    }
}
