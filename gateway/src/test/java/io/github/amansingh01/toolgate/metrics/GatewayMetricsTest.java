package io.github.amansingh01.toolgate.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.amansingh01.toolgate.audit.AuditDecision;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class GatewayMetricsTest {

    final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    final GatewayMetrics metrics = new GatewayMetrics(registry);

    @Test
    void methodTagsComeFromAFixedList() {
        assertThat(GatewayMetrics.method("tools/call")).isEqualTo("tools/call");
        assertThat(GatewayMetrics.method("notifications/initialized")).isEqualTo("notification");
        assertThat(GatewayMetrics.method("anything/an-agent-makes-up")).isEqualTo("other");
        assertThat(GatewayMetrics.method(null)).isEqualTo("response");
    }

    @Test
    void overheadIsTheRequestMinusTimeSpentUpstream() {
        metrics.startRequest();
        metrics.upstreamTime(TimeUnit.MILLISECONDS.toNanos(7));
        metrics.upstreamTime(TimeUnit.MILLISECONDS.toNanos(3));
        metrics.finishRequest("notes", "tools/call", TimeUnit.MILLISECONDS.toNanos(12));

        var tags = new String[] {"upstream", "notes", "method", "tools/call"};
        assertThat(registry.get("toolgate.requests").tags(tags).timer().totalTime(TimeUnit.MILLISECONDS)).isEqualTo(12.0);
        assertThat(registry.get("toolgate.overhead").tags(tags).timer().totalTime(TimeUnit.MILLISECONDS)).isEqualTo(2.0);
    }

    @Test
    void countsDecisionsByLayerAndUpstream() {
        metrics.decision(AuditDecision.LEAK_BLOCKED, "github");
        metrics.decision(AuditDecision.LEAK_BLOCKED, "github");
        metrics.decision(AuditDecision.SECRET_STORED, null);
        assertThat(registry.get("toolgate.decisions").tags("decision", "LEAK_BLOCKED", "upstream", "github")
                .counter().count()).isEqualTo(2.0);
        assertThat(registry.get("toolgate.decisions").tags("upstream", "none").counter().count()).isEqualTo(1.0);
    }
}
