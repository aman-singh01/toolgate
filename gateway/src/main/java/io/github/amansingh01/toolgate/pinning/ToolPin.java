package io.github.amansingh01.toolgate.pinning;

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

@Entity
@Table(name = "tool_pin")
public class ToolPin {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String upstream;

    @Column(name = "tool_name", nullable = false)
    private String toolName;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private PinStatus status;

    @Column(name = "pinned_hash")
    private String pinnedHash;

    @Column(name = "pinned_definition")
    private String pinnedDefinition;

    @Column(name = "pending_hash")
    private String pendingHash;

    @Column(name = "pending_definition")
    private String pendingDefinition;

    @Column(name = "first_seen_at", nullable = false)
    private Instant firstSeenAt;

    @Column(name = "last_seen_at", nullable = false)
    private Instant lastSeenAt;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Column(name = "decided_by")
    private String decidedBy;

    @Column(name = "change_count", nullable = false)
    private int changeCount;

    @Version
    private long version;

    protected ToolPin() {
    }

    public Long getId() {
        return id;
    }

    public String getUpstream() {
        return upstream;
    }

    public String getToolName() {
        return toolName;
    }

    public PinStatus getStatus() {
        return status;
    }

    public String getPinnedHash() {
        return pinnedHash;
    }

    public String getPinnedDefinition() {
        return pinnedDefinition;
    }

    public String getPendingHash() {
        return pendingHash;
    }

    public String getPendingDefinition() {
        return pendingDefinition;
    }

    public Instant getFirstSeenAt() {
        return firstSeenAt;
    }

    public Instant getLastSeenAt() {
        return lastSeenAt;
    }

    public Instant getDecidedAt() {
        return decidedAt;
    }

    public String getDecidedBy() {
        return decidedBy;
    }

    public int getChangeCount() {
        return changeCount;
    }

    public long getVersion() {
        return version;
    }

    /** True if an agent may see and call this tool right now. */
    public boolean isUsable() {
        return status == PinStatus.APPROVED;
    }

    /** The upstream now serves something other than the approved definition. */
    void markChanged(String newHash, String newDefinition, Instant now) {
        this.status = PinStatus.CHANGED;
        this.pendingHash = newHash;
        this.pendingDefinition = newDefinition;
        this.changeCount++;
        this.lastSeenAt = now;
    }

    /**
     * A tool waiting for review served yet another version; keep the newest for the reviewer.
     * Returns false (and changes nothing) if it is the version already waiting.
     */
    boolean updatePending(String newHash, String newDefinition, Instant now) {
        if (newHash.equals(this.pendingHash)) {
            return false;
        }
        this.pendingHash = newHash;
        this.pendingDefinition = newDefinition;
        this.changeCount++;
        this.lastSeenAt = now;
        return true;
    }

    void approvePending(String admin, Instant now) {
        this.pinnedHash = this.pendingHash;
        this.pinnedDefinition = this.pendingDefinition;
        this.pendingHash = null;
        this.pendingDefinition = null;
        this.status = PinStatus.APPROVED;
        this.decidedAt = now;
        this.decidedBy = admin;
    }

    void reject(String admin, Instant now) {
        this.status = PinStatus.REJECTED;
        this.decidedAt = now;
        this.decidedBy = admin;
    }
}
