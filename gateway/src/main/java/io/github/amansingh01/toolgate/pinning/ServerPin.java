package io.github.amansingh01.toolgate.pinning;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** The server version approved for one upstream, and the version it reported most recently. */
@Entity
@Table(name = "server_pin")
public class ServerPin {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String upstream;

    @Column(name = "server_name")
    private String serverName;

    @Column(name = "approved_version", nullable = false)
    private String approvedVersion;

    @Column(name = "reported_version", nullable = false)
    private String reportedVersion;

    @Column(name = "first_seen_at", nullable = false)
    private Instant firstSeenAt;

    @Column(name = "last_seen_at", nullable = false)
    private Instant lastSeenAt;

    @Column(name = "decided_at", nullable = false)
    private Instant decidedAt;

    @Column(name = "decided_by", nullable = false)
    private String decidedBy;

    protected ServerPin() {
    }

    public Long getId() {
        return id;
    }

    public String getUpstream() {
        return upstream;
    }

    public String getServerName() {
        return serverName;
    }

    public String getApprovedVersion() {
        return approvedVersion;
    }

    public String getReportedVersion() {
        return reportedVersion;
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

    /** The server reports a version nobody approved. */
    public boolean isHeld() {
        return !approvedVersion.equals(reportedVersion);
    }
}
