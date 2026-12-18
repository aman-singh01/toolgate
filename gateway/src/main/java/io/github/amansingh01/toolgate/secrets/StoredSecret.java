package io.github.amansingh01.toolgate.secrets;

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
import java.util.Arrays;
import java.util.List;

/** One real credential, stored encrypted, and the decoy the agent sees in its place. */
@Entity
@Table(name = "stored_secret")
public class StoredSecret {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true)
    private String name;

    /** The only upstream this credential may be sent to. */
    @Column(nullable = false)
    private String upstream;

    /** Comma-separated tool names on that upstream, or null for any tool. */
    @Column(name = "allowed_tools")
    private String allowedTools;

    @Column(nullable = false, unique = true)
    private String decoy;

    @Column(nullable = false)
    private byte[] ciphertext;

    @Column(nullable = false)
    private byte[] nonce;

    @Column(name = "key_version", nullable = false)
    private int keyVersion;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private SecretStatus status;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "created_by", nullable = false)
    private String createdBy;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    @Column(name = "revoked_by")
    private String revokedBy;

    @Version
    private long version;

    protected StoredSecret() {
    }

    public StoredSecret(String name, String upstream, List<String> allowedTools, String decoy,
                        SecretCipher.Sealed sealed, Instant createdAt, String createdBy) {
        this.name = name;
        this.upstream = upstream;
        this.allowedTools = allowedTools == null || allowedTools.isEmpty() ? null : String.join(",", allowedTools);
        this.decoy = decoy;
        this.ciphertext = sealed.ciphertext();
        this.nonce = sealed.nonce();
        this.keyVersion = SecretCipher.KEY_VERSION;
        this.status = SecretStatus.ACTIVE;
        this.createdAt = createdAt;
        this.createdBy = createdBy;
    }

    public void revoke(Instant at, String by) {
        this.status = SecretStatus.REVOKED;
        this.revokedAt = at;
        this.revokedBy = by;
    }

    public SecretCipher.Sealed sealed() {
        return new SecretCipher.Sealed(nonce, ciphertext);
    }

    public List<String> getAllowedTools() {
        return allowedTools == null ? List.of() : Arrays.stream(allowedTools.split(",")).map(String::strip).toList();
    }

    public Long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getUpstream() {
        return upstream;
    }

    public String getDecoy() {
        return decoy;
    }

    public int getKeyVersion() {
        return keyVersion;
    }

    public SecretStatus getStatus() {
        return status;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public Instant getRevokedAt() {
        return revokedAt;
    }

    public String getRevokedBy() {
        return revokedBy;
    }
}
