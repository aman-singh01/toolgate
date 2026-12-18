package io.github.amansingh01.toolgate.lab;

import java.util.Arrays;

/** Latency percentiles in milliseconds, from a sample of durations in nanoseconds. */
public record Stats(int count, double p50, double p95, double p99, double mean) {

    public static Stats of(long[] nanos) {
        if (nanos.length == 0) {
            return new Stats(0, 0, 0, 0, 0);
        }
        long[] sorted = nanos.clone();
        Arrays.sort(sorted);
        double mean = Arrays.stream(sorted).average().orElse(0) / 1e6;
        return new Stats(sorted.length, pct(sorted, 50), pct(sorted, 95), pct(sorted, 99), round(mean));
    }

    /** Nearest-rank percentile. */
    private static double pct(long[] sorted, int p) {
        int rank = (int) Math.ceil(p / 100.0 * sorted.length);
        return round(sorted[Math.max(0, rank - 1)] / 1e6);
    }

    static double round(double ms) {
        return Math.round(ms * 100) / 100.0;
    }
}
