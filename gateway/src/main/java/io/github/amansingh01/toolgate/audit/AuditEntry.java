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
        String agentSession,
        String actor) {

    public static AuditEntry of(String upstream, AuditDecision decision, String reason) {
        return new AuditEntry(upstream, null, null, null, null, decision, reason, null, null, null, null, null);
    }

    public AuditEntry session(String sessionId) {
        return new AuditEntry(upstream, sessionId, method, rpcId, toolName, decision, reason, arguments, upstreamStatus, durationMs, agentSession, actor);
    }

    public AuditEntry rpc(String method, String rpcId) {
        return new AuditEntry(upstream, sessionId, method, rpcId, toolName, decision, reason, arguments, upstreamStatus, durationMs, agentSession, actor);
    }

    public AuditEntry tool(String toolName) {
        return new AuditEntry(upstream, sessionId, method, rpcId, toolName, decision, reason, arguments, upstreamStatus, durationMs, agentSession, actor);
    }

    public AuditEntry arguments(JsonNode arguments) {
        return new AuditEntry(upstream, sessionId, method, rpcId, toolName, decision, reason, arguments, upstreamStatus, durationMs, agentSession, actor);
    }

    public AuditEntry upstreamStatus(Integer status) {
        return new AuditEntry(upstream, sessionId, method, rpcId, toolName, decision, reason, arguments, status, durationMs, agentSession, actor);
    }

    public AuditEntry durationMs(Long durationMs) {
        return new AuditEntry(upstream, sessionId, method, rpcId, toolName, decision, reason, arguments, upstreamStatus, durationMs, agentSession, actor);
    }

    /** The agent-level session: X-Toolgate-Session when the agent sends it, else derived from the MCP session. */
    public AuditEntry agent(String agentSession) {
        return new AuditEntry(upstream, sessionId, method, rpcId, toolName, decision, reason, arguments, upstreamStatus, durationMs, agentSession, actor);
    }

    /** The person behind it: who took an admin action, or approved the call that went through. */
    public AuditEntry actor(String actor) {
        return new AuditEntry(upstream, sessionId, method, rpcId, toolName, decision, reason, arguments, upstreamStatus, durationMs, agentSession, actor);
    }

    public AuditEntry withDecision(AuditDecision decision, String reason) {
        return new AuditEntry(upstream, sessionId, method, rpcId, toolName, decision, reason, arguments, upstreamStatus, durationMs, agentSession, actor);
    }
}
