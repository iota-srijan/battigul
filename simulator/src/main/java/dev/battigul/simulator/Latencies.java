package dev.battigul.simulator;

import java.util.Arrays;
import java.util.List;

/** Percentiles. The average hides the slow requests, and the slow requests are what people complain about. */
record Latencies(long count, double p50, double p95, double p99, double max) {

    static Latencies ofNanos(List<long[]> parts) {
        long[] all = parts.stream().flatMapToLong(Arrays::stream).sorted().toArray();
        if (all.length == 0) {
            return new Latencies(0, 0, 0, 0, 0);
        }
        return new Latencies(all.length, at(all, 0.50), at(all, 0.95), at(all, 0.99), all[all.length - 1] / 1e6);
    }

    private static double at(long[] sorted, double share) {
        return sorted[(int) Math.min(sorted.length - 1, Math.ceil(share * sorted.length) - 1)] / 1e6;
    }

    @Override
    public String toString() {
        return String.format("p50 %.1f ms, p95 %.1f ms, p99 %.1f ms, max %.1f ms", p50, p95, p99, max);
    }
}
