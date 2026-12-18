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
        Long durationMs,
        String agentSession) {

    public static AuditEntry of(String upstream, AuditDecision decision, String reason) {
        return new AuditEntry(upstream, null, null, null, null, decision, reason, null, null, null, null);
    }

    public AuditEntry session(String sessionId) {
        return new AuditEntry(upstream, sessionId, method, rpcId, toolName, decision, reason, arguments, upstreamStatus, durationMs, agentSession);
    }

    public AuditEntry rpc(String method, String rpcId) {
        return new AuditEntry(upstream, sessionId, method, rpcId, toolName, decision, reason, arguments, upstreamStatus, durationMs, agentSession);
    }

    public AuditEntry tool(String toolName) {
        return new AuditEntry(upstream, sessionId, method, rpcId, toolName, decision, reason, arguments, upstreamStatus, durationMs, agentSession);
    }

    public AuditEntry arguments(JsonNode arguments) {
        return new AuditEntry(upstream, sessionId, method, rpcId, toolName, decision, reason, arguments, upstreamStatus, durationMs, agentSession);
    }

    public AuditEntry upstreamStatus(Integer status) {
        return new AuditEntry(upstream, sessionId, method, rpcId, toolName, decision, reason, arguments, status, durationMs, agentSession);
    }

    public AuditEntry durationMs(Long durationMs) {
        return new AuditEntry(upstream, sessionId, method, rpcId, toolName, decision, reason, arguments, upstreamStatus, durationMs, agentSession);
    }

    /** The agent-level session: X-Toolgate-Session when the agent sends it, else derived from the MCP session. */
    public AuditEntry agent(String agentSession) {
        return new AuditEntry(upstream, sessionId, method, rpcId, toolName, decision, reason, arguments, upstreamStatus, durationMs, agentSession);
    }

    public AuditEntry withDecision(AuditDecision decision, String reason) {
        return new AuditEntry(upstream, sessionId, method, rpcId, toolName, decision, reason, arguments, upstreamStatus, durationMs, agentSession);
    }
}
