package dev.tickstage.skill.paper;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TickSamplesTest {
    @Test void computesNearestRanksOnlyOverMostRecentWindow() {
        var window = new TickSamples(100);
        assertEquals(0, window.snapshot().count());
        window.record(1_000_000_000L);
        assertEquals(1000, window.snapshot().p99());
        for (int i = 100; i > 0; i--) window.record(i * 1_000_000L);
        assertEquals(new TickSamples.Snapshot(100, 50, 95, 99, 100), window.snapshot());
        window.record(0);
        assertEquals(99, window.snapshot().max());
    }
}
