package io.github.amansingh01.toolgate.accounts;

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

/** One person who can use the admin API. Their token is kept only as a hash. */
@Entity
@Table(name = "account")
public class Account {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String username;

    @Column(name = "display_name")
    private String displayName;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Role role;

    /** Null for someone who only signs in through single sign-on. */
    @Column(name = "token_hash")
    private String tokenHash;

    @Column(name = "token_hint")
    private String tokenHint;

    @Column(nullable = false)
    private boolean enabled;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "created_by", nullable = false)
    private String createdBy;

    @Column(name = "token_issued_at")
    private Instant tokenIssuedAt;

    /** When the token stops working. Null for tokens issued before v0.4: see {@link #tokenExpiresAt(Duration)}. */
    @Column(name = "token_expires_at")
    private Instant tokenExpiresAt;

    @Column(name = "last_sso_at")
    private Instant lastSsoAt;

    @Column(name = "disabled_at")
    private Instant disabledAt;

    @Column(name = "disabled_by")
    private String disabledBy;

    @Column(name = "last_used_at")
    private Instant lastUsedAt;

    @Version
    private long version;

    protected Account() {
    }

    Account(String username, String displayName, Role role, String tokenHash, String tokenHint, Instant now, String by,
            Instant tokenExpiresAt) {
        this.username = username;
        this.displayName = displayName;
        this.role = role;
        this.tokenHash = tokenHash;
        this.tokenHint = tokenHint;
        this.enabled = true;
        this.createdAt = now;
        this.createdBy = by;
        this.tokenIssuedAt = tokenHash == null ? null : now;
        this.tokenExpiresAt = tokenHash == null ? null : tokenExpiresAt;
    }

    void newToken(String hash, String hint, Instant now, Instant expiresAt) {
        this.tokenHash = hash;
        this.tokenHint = hint;
        this.tokenIssuedAt = now;
        this.tokenExpiresAt = expiresAt;
    }

    void signedInWithSso(Instant now) {
        this.lastSsoAt = now;
    }

    /**
     * When the token stops working: as stored, or for a token issued before v0.4, one
     * {@code lifetime} after it was issued.
     */
    public Instant tokenExpiresAt(java.time.Duration lifetime) {
        if (tokenHash == null) {
            return null;
        }
        return tokenExpiresAt != null ? tokenExpiresAt : tokenIssuedAt.plus(lifetime);
    }

    public Instant getLastSsoAt() {
        return lastSsoAt;
    }

    void disable(String by, Instant now) {
        this.enabled = false;
        this.disabledBy = by;
        this.disabledAt = now;
    }

    void enable() {
        this.enabled = true;
        this.disabledBy = null;
        this.disabledAt = null;
    }

    void role(Role role) {
        this.role = role;
    }

    public Long getId() {
        return id;
    }

    public String getUsername() {
        return username;
    }

    public String getDisplayName() {
        return displayName;
    }

    public Role getRole() {
        return role;
    }

    public String getTokenHash() {
        return tokenHash;
    }

    public String getTokenHint() {
        return tokenHint;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public Instant getTokenIssuedAt() {
        return tokenIssuedAt;
    }

    public Instant getDisabledAt() {
        return disabledAt;
    }

    public String getDisabledBy() {
        return disabledBy;
    }

    public Instant getLastUsedAt() {
        return lastUsedAt;
    }
}
