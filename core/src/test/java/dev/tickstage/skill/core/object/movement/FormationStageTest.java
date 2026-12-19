package dev.tickstage.skill.core.object.movement;

import dev.tickstage.skill.core.projectile.Vec3;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FormationStageTest {
    private static final Vec3 ZERO = new Vec3(0, 0, 0), EAST = new Vec3(1, 0, 0), SOUTH = new Vec3(0, 0, 1);
    private static final FormationSpec BASE = new FormationSpec(6, 1.28, 1.25, 1.15, 1, 1, 13);
    private static final FormationSpec LINE = new FormationSpec(12, .9, 1, 2, 2, .75, 12);

    private MotionSpec spec(FormationSpec base, List<FormationStage> stages) {
        return new MotionSpec(2.4, 1.6, 6, .88, 32, .08, 4, 2, List.of(), base, 6, .14, 24, .62, stages);
    }

    @Test void validatesAndFreezesTheTimeline() {
        assertThrows(IllegalArgumentException.class, () -> new FormationStage(0, LINE));
        assertThrows(IllegalArgumentException.class, () -> new FormationStage(72001, LINE));
        var first = new FormationStage(13, LINE);
        assertThrows(IllegalArgumentException.class, () -> spec(null, List.of(first)));
        assertThrows(IllegalArgumentException.class, () -> spec(BASE, List.of(new FormationStage(12, LINE))));
        assertThrows(IllegalArgumentException.class, () -> spec(BASE, List.of(first, new FormationStage(24, BASE))));
        var list = new ArrayList<FormationStage>();
        for (int i = 0; i < 8; i++) list.add(new FormationStage(13 + 12 * i, LINE));
        var config = spec(BASE, list);
        list.add(new FormationStage(72000, LINE));
        assertThrows(IllegalArgumentException.class, () -> spec(BASE, list));
        assertEquals(8, config.stages().size());
        assertThrows(UnsupportedOperationException.class, config.stages()::clear);
    }

    @Test void unfoldsTwoRowsWithoutReversingTheBackRowThenRefoldsAndHolds() {
        var config = spec(BASE, List.of(new FormationStage(13, LINE), new FormationStage(27, BASE)));
        var paths = new FlightPath[12];
        for (int i = 0; i < paths.length; i++) paths[i] = new FlightPath(config, i, paths.length, ZERO);
        for (int tick = 1; tick <= 50; tick++) {
            for (int i = 0; i < paths.length; i++) {
                var path = paths[i];
                path.commit(path.next("formation", ZERO, null, tick, tick, EAST));
                assertTrue(path.velocity().length() <= config.speed() + 1e-8);
                for (int j = 0; j < i; j++)
                    assertTrue(path.position().subtract(paths[j].position()).length() >= .63,
                            "overlap at tick " + tick + " between " + i + " and " + j);
                int slot = BASE.assign(i, 12, 0, EAST);
                if (tick == 13 || tick >= 40) assertEquals(BASE.destination(ZERO, EAST, slot, 12), path.position());
                if (tick >= 25 && tick <= 27) assertEquals(LINE.destination(ZERO, EAST,
                        BASE.reassign(slot, 12, LINE), 12), path.position());
            }
        }
    }

    @Test void newStageStartsFromCommittedContactAndReentryResetsTheSequence() {
        var path = new FlightPath(spec(BASE, List.of(new FormationStage(13, LINE))), 0, 1, ZERO);
        path.next("formation", ZERO, null, 43, 13, EAST);
        Vec3 clipped = new Vec3(.25, 1, .5);
        path.commit(clipped);
        Vec3 first = path.next("formation", ZERO, null, 44, 14, EAST);
        double t = 1d / LINE.duration();
        assertEquals(clipped.add(LINE.destination(ZERO, EAST, 0, 1).subtract(clipped).multiply(t*t*(3-2*t))), first);
        path.commit(first);
        for (int tick = 15; tick <= 32; tick++) {
            var center = new Vec3(.02 * tick, 0, 0);
            path.commit(path.next("formation", center, null, tick + 30, tick, SOUTH));
            assertTrue(path.velocity().length() <= .88 + 1e-8);
            if (tick >= 25) assertEquals(LINE.destination(center, SOUTH, 0, 1), path.position());
        }
        for (int i = 1; i <= 13; i++) path.commit(path.next("formation", ZERO, null, 80 + i, i, EAST));
        assertEquals(BASE.destination(ZERO, EAST, 0, 1), path.position());
    }

    @Test void unevenRowsRetainEverySlotExactlyOnce() {
        var grid = new FormationSpec(4, .85, 1.1, 1, 2, .4, 8);
        for (int count = 1; count <= 64; count++) {
            for (int i = 0; i < count; i++) {
                int mapped = BASE.reassign(i, count, grid);
                assertEquals(i, grid.reassign(mapped, count, BASE));
            }
        }
    }
}
