package dev.tickstage.skill.core.object.movement;

import dev.tickstage.skill.core.projectile.Vec3;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PathFrameTest {
    private static final Vec3 ZERO = new Vec3(0, 0, 0);
    private static final Vec3 EAST = new Vec3(1, 0, 0);
    private static final Vec3 SOUTH = new Vec3(0, 0, 1);

    private static PathFrame frame(int tick, Vec3 local) {
        return new PathFrame(tick, local, "linear", null, null);
    }

    private static MotionSpec motion(List<PathFrame> path, double speed) {
        return new MotionSpec(2, 1, 5, speed, 16, .1, 2, 0, path);
    }

    @Test void composesCurvesAndEasedSegmentsWithExactEndpoints() {
        var frames = List.of(frame(0, ZERO),
                new PathFrame(4, new Vec3(4, 0, 0), "linear", new Vec3(0, 4, 0), new Vec3(4, 4, 0)),
                new PathFrame(8, ZERO, "easeIn", null, null));
        assertEquals(new Vec3(2, 3, 0), PathFrame.sample(frames, 2));
        assertEquals(new Vec3(4, 0, 0), PathFrame.sample(frames, 4));
        assertEquals(new Vec3(3, 0, 0), PathFrame.sample(frames, 6));
        assertEquals(ZERO, PathFrame.sample(frames, 8));
        assertEquals(PathFrame.sample(frames, 2), PathFrame.sample(frames, 72002));
        assertEquals(.4375, PathFrame.sample(List.of(frame(0, ZERO),
                new PathFrame(4, EAST, "easeOut", null, null)), 1).x());
        assertEquals(.15625, PathFrame.sample(List.of(frame(0, ZERO),
                new PathFrame(4, EAST, "easeInOut", null, null)), 1).x());
        var eased = List.of(frame(0, ZERO), new PathFrame(4, EAST, "easeIn", ZERO, ZERO));
        assertEquals(.015625, PathFrame.sample(eased, 2).x());
        assertEquals(EAST, PathFrame.sample(eased, 12));
    }

    @Test void localBasisFollowsOwnerYawAndPositionEvenAfterTheLastFrame() {
        var frames = List.of(frame(0, new Vec3(1, 1, 2)), frame(2, new Vec3(1, 1, 3)));
        var path = new FlightPath(motion(frames, 4), 0, 1, ZERO);
        assertEquals(new Vec3(-1, 1, 2), path.position());
        path.place(ZERO, EAST);
        assertEquals(new Vec3(2, 1, 1), path.position());
        var center = new Vec3(20, 3, 4);
        for (int i = 1; i <= 15; i++) {
            Vec3 next = path.next("orbit", center, null, i, i, new Vec3(1, 5, 0));
            assertTrue(next.subtract(path.position()).length() <= 4.000000001);
            path.commit(next);
        }
        assertEquals(new Vec3(23, 4, 5), path.position());
        assertTrue(path.arrived(center, 15, EAST));
        path.place(center, new Vec3(0, 1, 0));
        assertEquals(new Vec3(19, 4, 6), path.position());
    }

    @Test void slotsRotateAroundTheCurrentAnchor() {
        var s = motion(List.of(frame(0, SOUTH), frame(1, SOUTH)), 1);
        var left = new FlightPath(s, 1, 4, ZERO);
        assertEquals(-1, left.position().x(), 1e-12);
        assertEquals(0, left.position().z(), 1e-12);
        left.place(ZERO, EAST);
        assertEquals(0, left.position().x(), 1e-12);
        assertEquals(1, left.position().z(), 1e-12);
    }

    @Test void fastLoopCanBeInterceptedWithoutExceedingSpeedOrSnappingToTheOldOrbit() {
        var frames = List.of(frame(0, new Vec3(12, 5, 1)), frame(1, new Vec3(-12, -5, 0)),
                frame(3, new Vec3(12, 5, 1)));
        var path = new FlightPath(motion(frames, .45), 1, 3, ZERO);
        path.commit(new Vec3(28, 11, 15));
        for (int i = 1; i <= 300; i++) {
            Vec3 p = path.next("return", EAST, null, i + 43, i, EAST);
            assertTrue(p.subtract(path.position()).length() <= .450000001);
            path.commit(p);
            if (path.arrived(EAST, i + 43, EAST)) {
                assertEquals(PathFrame.sample(frames, i + 43).length(), p.subtract(EAST).length(), 1e-8);
                return;
            }
        }
        fail("Never reached the moving slot");
    }

    @Test void malformedAndMutablePathsCannotAlterTheProgram() {
        var source = new ArrayList<>(List.of(frame(0, ZERO), frame(1, SOUTH)));
        var spec = motion(source, 1);
        source.clear();
        assertEquals(2, spec.path().size());
        assertThrows(UnsupportedOperationException.class, () -> spec.path().clear());
        assertThrows(IllegalArgumentException.class, () -> motion(List.of(frame(1, EAST), frame(2, ZERO)), 1));
        assertThrows(IllegalArgumentException.class, () -> motion(List.of(frame(0, ZERO)), 1));
        assertThrows(IllegalArgumentException.class, () -> motion(List.of(frame(0, ZERO), frame(0, EAST)), 1));
        assertThrows(IllegalArgumentException.class, () -> motion(IntStream.range(0, 65)
                .mapToObj(i -> frame(i, ZERO)).toList(), 1));
        assertThrows(IllegalArgumentException.class, () -> new PathFrame(0, ZERO, "easeIn", null, null));
        assertThrows(IllegalArgumentException.class, () -> new PathFrame(0, ZERO, "linear", EAST, SOUTH));
        assertThrows(IllegalArgumentException.class, () -> new PathFrame(1, ZERO, "linear", EAST, null));
        assertThrows(IllegalArgumentException.class, () -> new PathFrame(1, ZERO, "unknown", null, null));
        assertThrows(IllegalArgumentException.class, () -> new PathFrame(1, ZERO, "linear", EAST, new Vec3(0, 13, 0)));
        assertThrows(IllegalArgumentException.class, () -> frame(72001, EAST));
    }
}
