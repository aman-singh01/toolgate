package io.github.amansingh01.toolgate.metrics;

import io.github.amansingh01.toolgate.audit.AuditDecision;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

/**
 * toolgate's own meters, for Prometheus and the Grafana dashboard.
 *
 * <ul>
 *   <li>{@code toolgate_decisions_total{decision, upstream}}: every audited decision, so blocks by
 *       layer can be graphed without reading the audit table.</li>
 *   <li>{@code toolgate_requests_seconds{upstream, method}}: each MCP message, end to end.</li>
 *   <li>{@code toolgate_overhead_seconds{upstream, method}}: the same minus the time spent waiting
 *       for the upstream server, which is the latency toolgate itself adds.</li>
 * </ul>
 *
 * Tag values come from configuration (upstream names) or a fixed list (methods), so a client
 * can't create new time series by sending made-up names. Meters are looked up once per tag
 * combination and kept, because building and registering a meter on every call showed up as a
 * real share of the gateway's CPU time under load.
 */
@Component
public class GatewayMetrics {

    private static final Set<String> METHODS = Set.of("initialize", "ping", "tools/list", "tools/call",
            "resources/list", "resources/read", "prompts/list", "prompts/get");
    private static final ThreadLocal<long[]> UPSTREAM_NANOS = ThreadLocal.withInitial(() -> new long[1]);

    private final MeterRegistry registry;
    private final Map<String, Counter> decisions = new ConcurrentHashMap<>();
    private final Map<String, Timer[]> requestTimers = new ConcurrentHashMap<>();

    public GatewayMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public void decision(AuditDecision decision, String upstream) {
        String up = upstream == null ? "none" : upstream;
        decisions.computeIfAbsent(decision.name() + '\u0000' + up, key -> Counter.builder("toolgate.decisions")
                        .description("Decisions toolgate recorded in its audit log")
                        .tag("decision", decision.name())
                        .tag("upstream", up)
                        .register(registry))
                .increment();
    }

    /** Called at the start of each request on the thread that handles it. */
    public void startRequest() {
        UPSTREAM_NANOS.get()[0] = 0;
    }

    /** Adds time spent waiting for an upstream server during the current request. */
    public void upstreamTime(long nanos) {
        UPSTREAM_NANOS.get()[0] += nanos;
    }

    public void finishRequest(String upstream, String method, long totalNanos) {
        String tag = method(method);
        long upstreamNanos = UPSTREAM_NANOS.get()[0];
        UPSTREAM_NANOS.remove();
        Timer[] timers = requestTimers.computeIfAbsent(upstream + '\u0000' + tag, key -> new Timer[] {
                Timer.builder("toolgate.requests")
                        .description("MCP messages handled, end to end")
                        .tag("upstream", upstream)
                        .tag("method", tag)
                        .register(registry),
                Timer.builder("toolgate.overhead")
                        .description("Time toolgate itself added to an MCP message, excluding the upstream server")
                        .tag("upstream", upstream)
                        .tag("method", tag)
                        .register(registry)
        });
        timers[0].record(totalNanos, TimeUnit.NANOSECONDS);
        timers[1].record(Math.max(0, totalNanos - upstreamNanos), TimeUnit.NANOSECONDS);
    }

    static String method(String method) {
        if (method == null) {
            return "response";
        }
        if (method.startsWith("notifications/")) {
            return "notification";
        }
        return METHODS.contains(method) ? method : "other";
    }
}
