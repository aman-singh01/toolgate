package io.github.amansingh01.toolgate.approval;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;

/** A tool call the Rule of Two held, and what a person decided about it. */
@Entity
@Table(name = "approval_request")
public class ApprovalRequest {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "agent_session", nullable = false)
    private String agentSession;

    /** The signed-in agent whose call was held; null for calls made without agent sign-in. */
    @Column(name = "agent_name")
    private String agentName;

    /** Who owned that agent when the call was held. */
    @Column(name = "agent_owner")
    private String agentOwner;

    @Column(nullable = false)
    private String upstream;

    @Column(name = "tool_name", nullable = false)
    private String toolName;

    @Column(name = "arguments_hash", nullable = false)
    private String argumentsHash;

    /** What the reviewer sees. Null when the audit settings say not to store arguments. */
    private String arguments;

    @Column(nullable = false)
    private String reason;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private ApprovalStatus status;

    @Column(name = "requested_at", nullable = false)
    private Instant requestedAt;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Column(name = "decided_by")
    private String decidedBy;

    private String note;

    @Column(name = "used_at")
    private Instant usedAt;

    @Version
    private long version;

    protected ApprovalRequest() {
    }

    ApprovalRequest(CallKey key, String agentName, String agentOwner, String arguments, String reason, Instant now,
                    Instant expiresAt) {
        this.agentSession = key.agentSession();
        this.agentName = agentName;
        this.agentOwner = agentOwner;
        this.upstream = key.upstream();
        this.toolName = key.toolName();
        this.argumentsHash = key.argumentsHash();
        this.arguments = arguments;
        this.reason = reason;
        this.status = ApprovalStatus.PENDING;
        this.requestedAt = now;
        this.expiresAt = expiresAt;
    }

    boolean expiredAt(Instant now) {
        return !now.isBefore(expiresAt);
    }

    void decide(ApprovalStatus decision, String by, String note, Instant now, Instant newExpiry) {
        this.status = decision;
        this.decidedBy = by;
        this.note = note;
        this.decidedAt = now;
        this.expiresAt = newExpiry;
    }

    void markUsed(Instant now) {
        this.status = ApprovalStatus.USED;
        this.usedAt = now;
    }

    void markExpired() {
        this.status = ApprovalStatus.EXPIRED;
    }

    public Long getId() {
        return id;
    }

    public String getAgentSession() {
        return agentSession;
    }

    public String getUpstream() {
        return upstream;
    }

    public String getToolName() {
        return toolName;
    }

    public String getArgumentsHash() {
        return argumentsHash;
    }

    public String getArguments() {
        return arguments;
    }

    public String getReason() {
        return reason;
    }

    public ApprovalStatus getStatus() {
        return status;
    }

    public Instant getRequestedAt() {
        return requestedAt;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public Instant getDecidedAt() {
        return decidedAt;
    }

    public String getDecidedBy() {
        return decidedBy;
    }

    public String getNote() {
        return note;
    }

    public Instant getUsedAt() {
        return usedAt;
    }

    public String getAgentName() {
        return agentName;
    }

    public String getAgentOwner() {
        return agentOwner;
    }
}
