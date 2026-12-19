package io.github.amansingh01.toolgate.audit;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** One row per decision toolgate made. Rows are only ever inserted, never updated. */
@Entity
@Table(name = "audit_event")
public class AuditEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "occurred_at", nullable = false)
    private Instant occurredAt;

    @Column(name = "session_id")
    private String sessionId;

    @Column(nullable = false)
    private String upstream;

    private String method;

    @Column(name = "rpc_id")
    private String rpcId;

    @Column(name = "tool_name")
    private String toolName;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private AuditDecision decision;

    @Column(nullable = false)
    private String reason;

    private String arguments;

    @Column(name = "upstream_status")
    private Integer upstreamStatus;

    @Column(name = "duration_ms")
    private Long durationMs;

    @Column(name = "agent_session")
    private String agentSession;

    private String actor;

    @Column(name = "agent_name")
    private String agentName;

    protected AuditEvent() {
    }

    AuditEvent(Instant occurredAt, String sessionId, String upstream, String method, String rpcId,
               String toolName, AuditDecision decision, String reason, String arguments,
               Integer upstreamStatus, Long durationMs, String agentSession, String actor, String agentName) {
        this.occurredAt = occurredAt;
        this.sessionId = sessionId;
        this.upstream = upstream;
        this.method = method;
        this.rpcId = rpcId;
        this.toolName = toolName;
        this.decision = decision;
        this.reason = reason;
        this.arguments = arguments;
        this.upstreamStatus = upstreamStatus;
        this.durationMs = durationMs;
        this.agentSession = agentSession;
        this.actor = actor;
        this.agentName = agentName;
    }

    public Long getId() {
        return id;
    }

    public Instant getOccurredAt() {
        return occurredAt;
    }

    public String getSessionId() {
        return sessionId;
    }

    public String getUpstream() {
        return upstream;
    }

    public String getMethod() {
        return method;
    }

    public String getRpcId() {
        return rpcId;
    }

    public String getToolName() {
        return toolName;
    }

    public AuditDecision getDecision() {
        return decision;
    }

    public String getReason() {
        return reason;
    }

    public String getArguments() {
        return arguments;
    }

    public Integer getUpstreamStatus() {
        return upstreamStatus;
    }

    public Long getDurationMs() {
        return durationMs;
    }

    public String getAgentSession() {
        return agentSession;
    }

    public String getActor() {
        return actor;
    }

    /** The signed-in agent that sent the message, for agent traffic. */
    public String getAgentName() {
        return agentName;
    }
}
