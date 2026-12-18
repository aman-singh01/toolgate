package io.github.amansingh01.toolgate.lab;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;

class StatsTest {

    @Test
    void nearestRankPercentilesInMilliseconds() {
        long[] nanos = LongStream.rangeClosed(1, 100).map(ms -> ms * 1_000_000).toArray();
        Stats stats = Stats.of(nanos);
        assertThat(stats.count()).isEqualTo(100);
        assertThat(stats.p50()).isEqualTo(50.0);
        assertThat(stats.p95()).isEqualTo(95.0);
        assertThat(stats.p99()).isEqualTo(99.0);
        assertThat(stats.mean()).isEqualTo(50.5);
    }

    @Test
    void anEmptySampleIsAllZeros() {
        assertThat(Stats.of(new long[0])).isEqualTo(new Stats(0, 0, 0, 0, 0));
    }
}
