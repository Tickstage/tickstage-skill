package dev.tickstage.skill.paper;

import java.util.Arrays;

/** Only sort on demand. Records engine.tick(), excluding synchronous command/input handlers. */
final class TickSamples {
    private final long[] nanos;
    private int count;
    private int next;

    TickSamples(int capacity) {
        if (capacity <= 0) throw new IllegalArgumentException("Empty sample window");
        nanos = new long[capacity];
    }

    void record(long elapsed) {
        nanos[next] = elapsed;
        if (++next == nanos.length) next = 0;
        if (count < nanos.length) count++;
    }

    record Snapshot(int count, double p50, double p95, double p99, double max) {}

    Snapshot snapshot() {
        if (count == 0) return new Snapshot(0, 0, 0, 0, 0);
        long[] sorted = Arrays.copyOf(nanos, count);
        Arrays.sort(sorted);
        return new Snapshot(count, rank(sorted, 50), rank(sorted, 95), rank(sorted, 99), rank(sorted, 100));
    }

    private static double rank(long[] sorted, int percentile) {
        return sorted[Math.ceilDiv(sorted.length * percentile, 100) - 1] / 1_000_000d;
    }
}
