package io.github.amansingh01.toolgate.audit;

import com.fasterxml.jackson.databind.JsonNode;

/** Builder-style description of an event before it is stored. */
public record AuditEntry(
        String upstream,
        String sessionId,
        String method,
        String rpcId,
        String toolName,
        AuditDecision decision,
        String reason,
        JsonNode arguments,
        Integer upstreamStatus,
        Long durationMs) {

    public static AuditEntry of(String upstream, AuditDecision decision, String reason) {
        return new AuditEntry(upstream, null, null, null, null, decision, reason, null, null, null);
    }

    public AuditEntry session(String sessionId) {
        return new AuditEntry(upstream, sessionId, method, rpcId, toolName, decision, reason, arguments, upstreamStatus, durationMs);
    }

    public AuditEntry rpc(String method, String rpcId) {
        return new AuditEntry(upstream, sessionId, method, rpcId, toolName, decision, reason, arguments, upstreamStatus, durationMs);
    }

    public AuditEntry tool(String toolName) {
        return new AuditEntry(upstream, sessionId, method, rpcId, toolName, decision, reason, arguments, upstreamStatus, durationMs);
    }

    public AuditEntry arguments(JsonNode arguments) {
        return new AuditEntry(upstream, sessionId, method, rpcId, toolName, decision, reason, arguments, upstreamStatus, durationMs);
    }

    public AuditEntry upstreamStatus(Integer status) {
        return new AuditEntry(upstream, sessionId, method, rpcId, toolName, decision, reason, arguments, status, durationMs);
    }

    public AuditEntry durationMs(Long durationMs) {
        return new AuditEntry(upstream, sessionId, method, rpcId, toolName, decision, reason, arguments, upstreamStatus, durationMs);
    }
}
