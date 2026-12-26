package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.geometry.AreaShape;
import dev.tickstage.skill.core.projectile.Vec3;
import dev.tickstage.skill.paper.LinkVfxBridge.Projection;
import dev.tickstage.skill.paper.LinkVfxBridge.Shape;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LinkVfxBridgeTest {
    @Test void projectionUsesMinecraftYawAndFullDimensions() {
        var sector = new AreaShape.Sector(7, 6, 125);
        assertEquals(new Projection(Shape.SECTOR, -90, 7, 0, 0, 125),
                Projection.of(sector, new Vec3(1, .5, 0), false));
        assertEquals(45, Projection.of(sector, new Vec3(-1, 0, 1), false).yaw());
        assertEquals(new Projection(Shape.BOX, 0, 0, 4, 9, 0),
                Projection.of(new AreaShape.Box(4, 2, 9), new Vec3(1, 0, 0), true));
        for (var shape : new AreaShape[]{new AreaShape.Cylinder(4, 3), new AreaShape.Sphere(4)}) {
            assertEquals(new Projection(Shape.CIRCLE, 0, 4, 0, 0, 360), Projection.of(shape, null, false));
            var ring = Projection.of(shape, null, true);
            assertEquals(Shape.RING, ring.shape());
            assertEquals(4, ring.radius());
            assertTrue(ring.width() > 0 && ring.width() < ring.radius());
        }
    }
}
