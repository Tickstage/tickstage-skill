package dev.tickstage.skill.core.object.movement;

import dev.tickstage.skill.core.projectile.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FormationSpecTest {
    static final Vec3 ZERO = new Vec3(0, 0, 0);
    static final Vec3 EAST = new Vec3(1, 0, 0);
    static final Vec3 SOUTH = new Vec3(0, 0, 1);
    static final FormationSpec GRID = new FormationSpec(6, 1.28, 1.25, 1.15, 1, 1, 13);
    static final MotionSpec SPEC = new MotionSpec(2.4, 1.6, 6, .88, 32, .08, 4, 2,
            List.of(), GRID, 6, .14, 24, .62);

    @Test void rowsAreStaggeredAndTheLastShortRowIsCentered() {
        var a = GRID.destination(ZERO, EAST, 0, 12);
        var b = GRID.destination(ZERO, EAST, 11, 12);
        assertEquals(0, a.x(), 1e-9);
        assertEquals(1.15, a.y());
        assertEquals(1.25, b.y() - a.y());
        assertEquals(.64, b.z() - a.z(), 1e-9);
        assertEquals(1.28, GRID.destination(ZERO, EAST, 1, 12).z() - a.z(), 1e-9);
        assertTrue(GRID.destination(ZERO, EAST, 2, 12).x() > .9);
        assertEquals(-.64, GRID.destination(ZERO, SOUTH, 6, 8).x(), 1e-9);
        assertEquals(.64, GRID.destination(ZERO, SOUTH, 7, 8).x(), 1e-9);
        assertEquals(0, GRID.destination(ZERO, SOUTH, 6, 7).x(), 1e-9);
    }

    @Test void transitionKeepsAllTwelveSeparatedAtEveryEntryPhaseAndFollowsTheAnchor() {
        for (int entry = 0; entry < 60; entry++) {
            var paths = new FlightPath[12];
            for (int i=0; i<12; i++) {
                paths[i] = new FlightPath(SPEC, i, 12, ZERO);
                paths[i].commit(ObjectMotion.orbit(ZERO, i, 12, entry, 2.4, 1.6, 6));
            }
            for (int t=1; t<=20; t++) {
                var center = new Vec3(t * .1, 0, 0);
                int low = 0;
                for (int i=0; i<12; i++) {
                    var p = paths[i];
                    Vec3 next = p.next("formation", center, null, entry+t, t, EAST);
                    p.commit(next);
                    assertTrue(p.velocity().length() <= SPEC.speed() + 1e-8);
                    for (int j=0; j<i; j++) {
                        double gap = p.position().subtract(paths[j].position()).length();
                        assertTrue(gap >= .65, "slot gap " + gap + " at " + entry + ":" + t);
                    }
                    if (t >= GRID.duration()) {
                        if (next.y() == GRID.height()) low++;
                        else assertEquals(GRID.height() + GRID.rowHeight(), next.y(), 1e-8);
                        if (t > GRID.duration()) assertEquals(.1, p.velocity().x(), 1e-8);
                    }
                }
                if (t >= GRID.duration()) assertEquals(6, low);
            }
        }
    }

    @Test void lookingStraightUpUsesTheSameFallbackForAssignmentAndPlacement() {
        var up = new Vec3(0, 1, 0);
        for (int i = 0; i < 12; i++) {
            assertEquals(GRID.assign(i, 12, 42, SOUTH), GRID.assign(i, 12, 42, up));
            assertEquals(GRID.destination(ZERO, SOUTH, i, 12), GRID.destination(ZERO, up, i, 12));
        }
    }

    @Test void turnsAreBoundedThroughVerticalOppositeAndZeroDirections() {
        var path = new FlightPath(SPEC, 0, 1, ZERO);
        assertEquals(SOUTH, path.facing(ZERO, ZERO));
        assertEquals(EAST, path.facing(EAST, ZERO));
        for (var origin : List.of(EAST, new Vec3(0, 1, 0), new Vec3(0, -1, 0), SOUTH)) {
            for (var goal : List.of(origin.multiply(-1), new Vec3(-1, 1, .01), new Vec3(0, -1, 0))) {
                Vec3 axis = origin;
                for (int i=0; i<10; i++) {
                    Vec3 next = path.facing(axis, goal);
                    assertEquals(1, next.length(), 1e-9);
                    assertTrue(next.dot(axis) >= Math.cos(Math.toRadians(24)) - 1e-9);
                    assertTrue(next.dot(goal) >= axis.dot(goal) - 1e-9);
                    axis = next;
                }
                assertEquals(1, goal.normalize().dot(axis), 1e-9);
            }
        }
    }

    @Test void launchStartsOnTargetAcceleratesAndStopsAtTheGoal() {
        var path = new FlightPath(SPEC, 0, 1, ZERO);
        path.commit(path.position().subtract(EAST));
        var target = path.position().add(EAST.multiply(5));
        for (int t=1; t<=12; t++) {
            double distance = target.subtract(path.position()).length();
            path.commit(path.next("seek", ZERO, target, 100+t, t, EAST));
            assertEquals(Math.min(distance, Math.min(.88, t*.14)), path.velocity().x(), 1e-9);
            assertEquals(0, path.velocity().y());
            assertTrue(path.position().x() <= target.x());
        }
        assertEquals(target,path.position());
    }

    @Test void invalidControlsAreRejectedAtConstruction() {
        assertThrows(IllegalArgumentException.class, () -> new FormationSpec(0, 1, 1, 1, 1, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new FormationSpec(1, .29, 1, 1, 1, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new FormationSpec(1, 1, Double.NaN, 1, 1, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new FormationSpec(2, 1, 1, 9, 1, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new FormationSpec(2, 1, 1, 1, 7, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new FormationSpec(6, 1, 1, 1, 1, 7, 1));
        assertThrows(IllegalArgumentException.class, () -> new FormationSpec(6, 1, 1, 1, 1, 1, 81));
        assertThrows(IllegalArgumentException.class, () -> new MotionSpec(1,1,0,1,4,0,5,0,List.of(),GRID,41,1,1,1));
        assertThrows(IllegalArgumentException.class, () -> new MotionSpec(1,1,0,1,4,0,5,0,List.of(),GRID,1,-1,1,1));
        assertThrows(IllegalArgumentException.class, () -> new MotionSpec(1,1,0,1,4,0,5,0,List.of(),GRID,1,1,0,1));
        assertThrows(IllegalArgumentException.class, () -> new MotionSpec(1,1,0,1,4,0,5,0,List.of(),GRID,1,1,1,2.1));
        var simple = new MotionSpec(1,1,0,1,4,0,5,0);
        assertNull(simple.formation());
        assertEquals(30,simple.turn());
        assertEquals(0,simple.tip());
    }
}
