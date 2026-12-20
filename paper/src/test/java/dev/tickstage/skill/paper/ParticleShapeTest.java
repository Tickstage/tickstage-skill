package dev.tickstage.skill.paper;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ParticleShapeTest {
    @Test void builtInsAreBoundedAndPeriodic() {
        assertNull(ParticleShape.find("studio:external"));
        for (var shape : ParticleShape.values()) {
            assertSame(shape, ParticleShape.find(shape.id));
            assertTrue(dev.tickstage.skill.core.Action.Fx.instant(shape.id));
            for (int tick = 0; tick < 80; tick++) for (int i = 0; i < 32; i++) {
                var point = shape.sample(i, tick);
                assertTrue(point.length() < 8);
                assertEquals(point, shape.sample(i, tick + 80));
            }
        }
    }
}
