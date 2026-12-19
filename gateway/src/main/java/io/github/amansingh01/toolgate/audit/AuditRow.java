package io.github.amansingh01.toolgate.audit;

import java.time.Instant;

/**
 * One decision, ready to be inserted into {@code audit_event}. Text is cut to the column widths
 * here, so one oversized value (a long JSON-RPC id, say) can never make a whole batch fail.
 */
record AuditRow(Instant occurredAt, String sessionId, String upstream, String method, String rpcId,
                String toolName, AuditDecision decision, String reason, String arguments,
                Integer upstreamStatus, Long durationMs, String agentSession, String actor, String agentName) {

    AuditRow {
        sessionId = cut(sessionId, 255);
        upstream = cut(upstream == null ? "none" : upstream, 100);
        method = cut(method, 100);
        rpcId = cut(rpcId, 255);
        toolName = cut(toolName, 255);
        reason = reason == null ? "" : reason;
        agentSession = cut(agentSession, 255);
        actor = cut(actor, 64);
        agentName = cut(agentName, 64);
    }

    private static String cut(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
