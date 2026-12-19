package io.github.amansingh01.toolgate.agents;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;

/**
 * One agent that may use toolgate's MCP endpoint. It signs in with its own token (kept only as a
 * hash), or with an OAuth access token whose client id matches {@code oauthClientId}, or both.
 */
@Entity
@Table(name = "agent")
public class AgentAccount {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String name;

    @Column(name = "display_name")
    private String displayName;

    @Column(nullable = false)
    private String owner;

    @Column(name = "token_hash")
    private String tokenHash;

    @Column(name = "token_hint")
    private String tokenHint;

    @Column(name = "oauth_client_id")
    private String oauthClientId;

    /** One server per line. */
    @Column(name = "allowed_servers", nullable = false)
    private String allowedServers;

    /** One tool pattern per line. */
    @Column(name = "allowed_tools", nullable = false)
    private String allowedTools;

    @Column(name = "calls_per_minute")
    private Integer callsPerMinute;

    @Column(nullable = false)
    private boolean enabled;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "created_by", nullable = false)
    private String createdBy;

    @Column(name = "token_issued_at")
    private Instant tokenIssuedAt;

    @Column(name = "disabled_at")
    private Instant disabledAt;

    @Column(name = "disabled_by")
    private String disabledBy;

    @Column(name = "last_used_at")
    private Instant lastUsedAt;

    @Version
    private long version;

    protected AgentAccount() {
    }

    AgentAccount(String name, String displayName, String owner, AgentRules rules, String oauthClientId,
                 Instant now, String by) {
        this.name = name;
        this.displayName = displayName;
        this.owner = owner;
        this.oauthClientId = oauthClientId;
        rules(rules);
        this.enabled = true;
        this.createdAt = now;
        this.createdBy = by;
    }

    void newToken(String hash, String hint, Instant now) {
        this.tokenHash = hash;
        this.tokenHint = hint;
        this.tokenIssuedAt = now;
    }

    void rules(AgentRules rules) {
        this.allowedServers = String.join("\n", rules.servers());
        this.allowedTools = String.join("\n", rules.tools());
        this.callsPerMinute = rules.callsPerMinute();
    }

    void owner(String owner) {
        this.owner = owner;
    }

    void oauthClientId(String clientId) {
        this.oauthClientId = clientId;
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

    public AgentRules getRules() {
        return new AgentRules(lines(allowedServers), lines(allowedTools), callsPerMinute);
    }

    public AgentPrincipal principal(String signIn) {
        return new AgentPrincipal(name, owner, getRules(), signIn);
    }

    private static List<String> lines(String text) {
        return text == null || text.isEmpty() ? List.of() : Arrays.asList(text.split("\n"));
    }

    public Long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getDisplayName() {
        return displayName;
    }

    public String getOwner() {
        return owner;
    }

    public String getTokenHash() {
        return tokenHash;
    }

    public String getTokenHint() {
        return tokenHint;
    }

    public String getOauthClientId() {
        return oauthClientId;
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
