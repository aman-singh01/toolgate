package io.github.amansingh01.toolgate.config;

import io.github.amansingh01.toolgate.provenance.DataLabel;
import io.github.amansingh01.toolgate.provenance.PolicyMode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.validation.annotation.Validated;

/**
 * Everything toolgate needs to know at startup: which MCP servers sit behind it,
 * how strict pinning is, what the audit log keeps, how admins authenticate and how stored
 * secrets are encrypted.
 */
@Validated
@ConfigurationProperties(prefix = "toolgate")
public record ToolgateProperties(
        @Valid Map<String, Upstream> upstreams,
        @Valid @NotNull Pinning pinning,
        @Valid @NotNull Audit audit,
        @Valid Auth auth,
        @Valid Secrets secrets,
        @Valid Policy policy,
        @Valid Sessions sessions,
        @Valid Process process,
        @Valid Agents agents) {

    @ConstructorBinding
    public ToolgateProperties {
        upstreams = upstreams == null ? Map.of() : Map.copyOf(new LinkedHashMap<>(upstreams));
        policy = policy == null ? new Policy(null, null, null, null, null) : policy;
        auth = auth == null ? new Auth(null, null, null, null, null) : auth;
        process = process == null ? new Process(null) : process;
        sessions = sessions == null ? new Sessions(null, null, null, null, null) : sessions;
        agents = agents == null ? new Agents(null, null, null, null, null, null, null) : agents;
        secrets = secrets == null ? new Secrets(null, null) : secrets;
    }

    /** Older code and tests build the properties without agent settings: they get the defaults. */
    public ToolgateProperties(Map<String, Upstream> upstreams, Pinning pinning, Audit audit, Auth auth, Secrets secrets,
                              Policy policy, Sessions sessions, Process process) {
        this(upstreams, pinning, audit, auth, secrets, policy, sessions, process, null);
    }

    /**
     * Agents and how they sign in to {@code /mcp}. With {@code requireSignIn} (the default) every
     * MCP request needs {@code Authorization: Bearer} with an agent's token ({@code tga_...},
     * see {@code /admin/agents}) or, when {@code oauth} is set, an access token from that
     * authorization server. Each agent only reaches the servers and tools its rules allow.
     *
     * <p>{@code bootstrapToken}, if set, creates an agent called {@code bootstrapName} that may use
     * everything, once, on a fresh database: enough for a first run. {@code cacheTtl} is how long
     * an instance remembers a signed-in agent before reading it again, so a change made on another
     * instance applies within that time. {@code sessionBindingTtl} is how long toolgate remembers
     * which agent opened an MCP session.
     */
    public record Agents(Boolean requireSignIn, String bootstrapName, String bootstrapToken, Duration cacheTtl,
                         Duration sessionBindingTtl, @Valid OAuth oauth, String bootstrapOwner) {

        public Agents(Boolean requireSignIn, String bootstrapName, String bootstrapToken, Duration cacheTtl,
                      Duration sessionBindingTtl, OAuth oauth) {
            this(requireSignIn, bootstrapName, bootstrapToken, cacheTtl, sessionBindingTtl, oauth, null);
        }

        @ConstructorBinding
        public Agents {
            requireSignIn = requireSignIn == null || requireSignIn;
            bootstrapName = bootstrapName == null || bootstrapName.isBlank() ? "bootstrap-agent" : bootstrapName;
            bootstrapToken = bootstrapToken == null || bootstrapToken.isBlank() ? null : bootstrapToken;
            cacheTtl = cacheTtl == null || cacheTtl.isNegative() ? Duration.ofSeconds(2) : cacheTtl;
            sessionBindingTtl = sessionBindingTtl == null || sessionBindingTtl.isNegative() || sessionBindingTtl.isZero()
                    ? Duration.ofDays(7) : sessionBindingTtl;
            oauth = oauth == null ? new OAuth(null, null, null, null) : oauth;
            bootstrapOwner = bootstrapOwner == null || bootstrapOwner.isBlank() ? null : bootstrapOwner;
        }

        @Override
        public String toString() {
            return "Agents[requireSignIn=" + requireSignIn + ", bootstrapName=" + bootstrapName
                    + ", bootstrapToken=<hidden>, cacheTtl=" + cacheTtl + ", oauth=" + oauth + "]";
        }
    }

    /**
     * OAuth sign-in for agents, as the MCP authorization spec describes: toolgate is the resource
     * server, and an authorization server you run (Keycloak, Okta, Auth0, Entra ID...) issues the
     * access tokens. {@code issuer} is that server; toolgate fetches its signing keys from
     * {@code jwkSetUri}, or finds them through the issuer's discovery document when that is not
     * set. {@code resource} is toolgate's MCP address as agents know it (for example
     * {@code https://toolgate.example.com/mcp}): it is published in the protected resource
     * metadata, and a token is only accepted if its audience includes it. {@code clientIdClaim}
     * names the claim that identifies the agent ({@code client_id} by default, then {@code azp},
     * then {@code sub}); an agent signs in only if one of its accounts has that OAuth client id.
     */
    public record OAuth(String issuer, URI jwkSetUri, String resource, String clientIdClaim) {

        public OAuth {
            issuer = issuer == null || issuer.isBlank() ? null : issuer.strip();
            resource = resource == null || resource.isBlank() ? null : resource.strip();
            clientIdClaim = clientIdClaim == null || clientIdClaim.isBlank() ? "client_id" : clientIdClaim;
            if (issuer != null && resource == null) {
                throw new IllegalArgumentException("toolgate.agents.oauth.resource must be set with an issuer: "
                        + "it is the audience access tokens must carry (toolgate's /mcp address)");
            }
        }

        public boolean enabled() {
            return issuer != null;
        }
    }

    /**
     * One MCP server reachable through toolgate at {@code /mcp/{name}}: either a remote server at
     * {@code url} (Streamable HTTP), or a local server that toolgate starts itself from
     * {@code command} and talks to over stdin and stdout.
     *
     * <p>A local server gets one process per agent session, started when the agent sends
     * {@code initialize}. It does not inherit toolgate's environment, which holds the master key
     * and the database password: it sees only {@code PATH}, {@code HOME}, {@code LANG},
     * {@code LC_ALL}, {@code TZ} and {@code TMPDIR}, plus what {@code env} sets for it. At most
     * {@code maxProcesses} run at once for one upstream, and a process with no calls for
     * {@code idleTimeout} is stopped.
     */
    public record Upstream(
            URI url,
            List<String> command,
            Map<String, String> env,
            String workingDir,
            Map<String, String> headers,
            Duration timeout,
            Integer maxProcesses,
            Duration idleTimeout,
            Boolean pinVersion,
            Integrity integrity) {

        @ConstructorBinding
        public Upstream {
            pinVersion = pinVersion != null && pinVersion;
            if (integrity != null && url != null) {
                throw new IllegalArgumentException("integrity checks the files of a local server toolgate starts; "
                        + "a remote server (url) can only be pinned to its version (pin-version)");
            }
            command = command == null ? List.of() : List.copyOf(command);
            env = env == null ? Map.of() : Map.copyOf(env);
            headers = headers == null ? Map.of() : Map.copyOf(headers);
            timeout = timeout == null ? Duration.ofSeconds(30) : timeout;
            maxProcesses = maxProcesses == null || maxProcesses <= 0 ? 20 : maxProcesses;
            idleTimeout = idleTimeout == null || idleTimeout.isNegative() || idleTimeout.isZero()
                    ? Duration.ofMinutes(10) : idleTimeout;
            if ((url == null) == command.isEmpty()) {
                throw new IllegalArgumentException("an upstream needs either a url (a remote MCP server) "
                        + "or a command (a local server toolgate starts), not both and not neither");
            }
        }

        /** A remote server over Streamable HTTP. */
        public Upstream(URI url, Map<String, String> headers, Duration timeout) {
            this(url, null, null, null, headers, timeout, null, null, null, null);
        }

        /** A local server that toolgate starts and talks to over stdio. */
        public static Upstream local(List<String> command, Map<String, String> env, Duration timeout) {
            return new Upstream(null, command, env, null, null, timeout, null, null, null, null);
        }

        public boolean isLocal() {
            return url == null;
        }
    }

    /**
     * A local server's files, pinned by checksum: before starting the server toolgate hashes
     * {@code file} (a jar, a script, a binary, or a directory such as an installed npm package)
     * and refuses to start it if the SHA-256 is not {@code sha256}. Unlike a server's version,
     * this is not the server's own claim.
     */
    public record Integrity(@NotNull String file, @NotNull String sha256) {
    }

    /**
     * Tool pinning. With {@code recheckOnCall} (the default) every {@code tools/call} is checked
     * against the upstream's current definition of the tool, not only against what the agent last
     * listed. The upstream's list is kept for {@code recheckMaxAge}, so this costs about one
     * {@code tools/list} per upstream every two seconds rather than one per call; {@code 0s}
     * fetches it before every call.
     *
     * <p>With {@code scanNewTools} (the default) a tool seen for the first time is checked for
     * signs of tool poisoning ({@code PoisoningScanner}); one that looks poisoned is held for an
     * admin to review instead of being pinned on trust.
     */
    public record Pinning(@NotNull PinMode mode, Boolean recheckOnCall, Duration recheckMaxAge, Boolean scanNewTools) {

        @ConstructorBinding
        public Pinning {
            recheckOnCall = recheckOnCall == null || recheckOnCall;
            recheckMaxAge = recheckMaxAge == null || recheckMaxAge.isNegative() ? Duration.ofSeconds(2) : recheckMaxAge;
            scanNewTools = scanNewTools == null || scanNewTools;
        }

        public Pinning(PinMode mode) {
            this(mode, null, null, null);
        }
    }

    public enum PinMode {
        /** Pin a tool the first time it is seen and let it through. Later changes are still blocked. */
        TRUST_ON_FIRST_USE,
        /** Hide and block every new tool until an admin approves it. */
        REQUIRE_APPROVAL
    }

    /**
     * The audit log. In {@code BATCHED} mode (the default) decisions go into a bounded in-memory
     * queue and one writer thread stores them in batches, so a call no longer waits for its own
     * database commit. The window where a decision is made but not yet stored is bounded twice:
     * by {@code queueCapacity} rows and by {@code maxLag}. If the oldest unwritten decision is
     * older than {@code maxLag}, or the queue stays full for {@code enqueueTimeout}, toolgate
     * refuses new calls instead of letting them through unrecorded. {@code SYNC} writes every
     * decision in its own transaction before the reply goes back, as v0.1 did.
     */
    public record Audit(boolean storeArguments, int maxArgumentChars, AuditWriteMode writeMode,
                        int batchSize, int queueCapacity, Duration maxLag, Duration enqueueTimeout) {

        public Audit {
            maxArgumentChars = maxArgumentChars <= 0 ? 4096 : maxArgumentChars;
            writeMode = writeMode == null ? AuditWriteMode.BATCHED : writeMode;
            batchSize = batchSize <= 0 ? 500 : batchSize;
            queueCapacity = queueCapacity <= 0 ? 10_000 : queueCapacity;
            maxLag = maxLag == null ? Duration.ofSeconds(2) : maxLag;
            enqueueTimeout = enqueueTimeout == null ? Duration.ofSeconds(1) : enqueueTimeout;
        }
    }

    public enum AuditWriteMode {
        /** Queue decisions and store them in batches from one writer thread. */
        BATCHED,
        /** Store each decision in its own transaction before answering (v0.1 behaviour). */
        SYNC
    }

    /**
     * Where per-session provenance lives. {@code MEMORY} keeps it inside one toolgate process,
     * which is enough for a single instance. {@code REDIS} keeps it in Redis, so several toolgate
     * instances behind a load balancer see the same session no matter which one a call lands on.
     * {@code lockLease} is how long one instance may hold a session while it decides a call;
     * {@code lockWait} is how long a call waits for a session another call is holding before
     * toolgate refuses it.
     */
    public record Sessions(SessionStoreType store, URI redisUrl, String redisKeyPrefix,
                           Duration lockLease, Duration lockWait) {

        public Sessions {
            store = store == null ? SessionStoreType.MEMORY : store;
            redisUrl = redisUrl == null ? URI.create("redis://localhost:6379") : redisUrl;
            redisKeyPrefix = redisKeyPrefix == null || redisKeyPrefix.isBlank() ? "toolgate:" : redisKeyPrefix;
            lockLease = lockLease == null ? Duration.ofSeconds(10) : lockLease;
            lockWait = lockWait == null ? Duration.ofSeconds(5) : lockWait;
        }
    }

    /**
     * toolgate's own process. {@code nonDumpable} (the default, Linux only) stops other processes
     * of the same OS user, such as local MCP servers, from reading its environment and memory
     * through /proc. Turn it off to attach a debugger or take a core dump.
     */
    public record Process(Boolean nonDumpable) {

        public Process {
            nonDumpable = nonDumpable == null || nonDumpable;
        }
    }

    public enum SessionStoreType {
        MEMORY,
        REDIS
    }

    /**
     * Who may use the admin API. Each person has their own account and token (see
     * {@code /admin/accounts}). On a fresh database toolgate creates the first admin,
     * {@code bootstrapUsername}, with {@code bootstrapToken}, which the operator chooses; once that
     * account exists the setting is ignored, so rotate the token through the API after the first
     * start. {@code metricsKey} is optional: sent as {@code Authorization: Bearer <key>}, it can read
     * {@code /actuator/prometheus} and nothing else, so a Prometheus server needs no account.
     */
    public record Auth(String bootstrapUsername, String bootstrapToken, String metricsKey, Duration tokenLifetime,
                       @Valid Oidc oidc) {

        @ConstructorBinding
        public Auth {
            bootstrapUsername = bootstrapUsername == null || bootstrapUsername.isBlank() ? "admin" : bootstrapUsername;
            bootstrapToken = bootstrapToken == null || bootstrapToken.isBlank() ? null : bootstrapToken;
            metricsKey = metricsKey == null || metricsKey.isBlank() ? null : metricsKey;
            tokenLifetime = tokenLifetime == null || tokenLifetime.isNegative() || tokenLifetime.isZero()
                    ? Duration.ofDays(90) : tokenLifetime;
            oidc = oidc == null ? new Oidc(null, null, null, null, null, null, null, null, null) : oidc;
        }

        public Auth(String bootstrapUsername, String bootstrapToken, String metricsKey) {
            this(bootstrapUsername, bootstrapToken, metricsKey, null, null);
        }

        @Override
        public String toString() {
            return "Auth[bootstrapUsername=" + bootstrapUsername + ", bootstrapToken=<hidden>, metricsKey=<hidden>, "
                    + "tokenLifetime=" + tokenLifetime + ", oidc=" + oidc + "]";
        }
    }

    /**
     * Single sign-on for people: toolgate accepts a signed JWT (an ID token or access token) from
     * the company's OpenID Connect provider, such as Google, Okta, Entra ID or Keycloak, in place of
     * a toolgate token. {@code issuer} is the provider; its keys come from {@code jwkSetUri}, or
     * from its discovery document when that is not set. {@code audience} is toolgate's client id
     * there: a token issued for any other app is refused.
     *
     * <p>{@code usernameClaim} ({@code email} by default) names the toolgate account. With
     * {@code adminGroups}, {@code approverGroups} or {@code viewerGroups} set, the person's role
     * comes from the {@code groupsClaim} on every sign-in (the highest one that matches), the account
     * is created on first sign-in when {@code autoCreate} is on, and someone in none of those groups
     * is refused. Without groups, only people who already have an account can sign in, with the role
     * it has. A disabled account stays locked out either way.
     */
    public record Oidc(String issuer, URI jwkSetUri, String audience, String usernameClaim, String groupsClaim,
                       List<String> adminGroups, List<String> approverGroups, List<String> viewerGroups,
                       Boolean autoCreate) {

        public Oidc {
            issuer = issuer == null || issuer.isBlank() ? null : issuer.strip();
            audience = audience == null || audience.isBlank() ? null : audience.strip();
            usernameClaim = usernameClaim == null || usernameClaim.isBlank() ? "email" : usernameClaim;
            groupsClaim = groupsClaim == null || groupsClaim.isBlank() ? "groups" : groupsClaim;
            adminGroups = clean(adminGroups);
            approverGroups = clean(approverGroups);
            viewerGroups = clean(viewerGroups);
            autoCreate = autoCreate == null || autoCreate;
            if (issuer != null && audience == null) {
                throw new IllegalArgumentException("toolgate.auth.oidc.audience must be set with an issuer: it is "
                        + "toolgate's client id at the identity provider, so tokens for other apps are refused");
            }
        }

        public boolean enabled() {
            return issuer != null;
        }

        public boolean rolesFromGroups() {
            return !adminGroups.isEmpty() || !approverGroups.isEmpty() || !viewerGroups.isEmpty();
        }

        private static List<String> clean(List<String> groups) {
            return groups == null ? List.of() : groups.stream().filter(g -> g != null && !g.isBlank()).map(String::strip).toList();
        }
    }

    /**
     * The secret store. Each stored credential is encrypted with its own data key, and the data
     * key is kept only wrapped by the key {@code provider}:
     * <ul>
     *   <li>{@code LOCAL} (the default): toolgate's {@code masterKey}, a base64-encoded 256-bit AES
     *       key. To rotate it, make the new key {@code masterKey}, list the old one in
     *       {@code previousMasterKeys}, and call {@code POST /admin/secrets/rotate}.</li>
     *   <li>{@code VAULT}: a key in HashiCorp Vault's Transit engine (or OpenBao's), which never
     *       leaves Vault, so toolgate holds no master key. Rotate it in Vault, then call the same
     *       endpoint. A {@code masterKey} set alongside lets rows made with it move to Vault.</li>
     * </ul>
     * {@code refreshInterval} is how often each instance reloads the store, so several toolgate
     * instances behind a load balancer agree within that window; {@code dataKeyCache} is how long an
     * unwrapped data key is kept in memory, so Vault isn't asked on every reload.
     */
    public record Secrets(String masterKey, Duration refreshInterval, KeyProviderType provider,
                          List<String> previousMasterKeys, Duration dataKeyCache, @Valid Vault vault) {

        @ConstructorBinding
        public Secrets {
            masterKey = masterKey == null || masterKey.isBlank() ? null : masterKey;
            refreshInterval = refreshInterval == null ? Duration.ofSeconds(30) : refreshInterval;
            provider = provider == null ? KeyProviderType.LOCAL : provider;
            previousMasterKeys = previousMasterKeys == null ? List.of()
                    : previousMasterKeys.stream().filter(k -> k != null && !k.isBlank()).toList();
            dataKeyCache = dataKeyCache == null || dataKeyCache.isNegative() ? Duration.ofMinutes(5) : dataKeyCache;
            vault = vault == null ? new Vault(null, null, null, null, null, null, null, null, null) : vault;
        }

        public Secrets(String masterKey, Duration refreshInterval) {
            this(masterKey, refreshInterval, null, null, null, null);
        }

        @Override
        public String toString() {
            return "Secrets[masterKey=<hidden>, provider=" + provider + ", previousMasterKeys=" + previousMasterKeys.size()
                    + ", refreshInterval=" + refreshInterval + ", vault=" + vault + "]";
        }
    }

    public enum KeyProviderType {
        LOCAL,
        VAULT
    }

    /**
     * HashiCorp Vault (or OpenBao) for {@code provider: VAULT}. toolgate signs in with {@code token},
     * or with AppRole ({@code roleId} and {@code secretId}, at {@code approlePath}), and uses the
     * Transit key {@code keyName} mounted at {@code transitPath}. It needs the encrypt, decrypt and
     * rewrap permissions on that key and read on its metadata, nothing else.
     */
    public record Vault(URI address, String token, String roleId, String secretId, String approlePath,
                        String transitPath, String keyName, String namespace, Duration timeout) {

        public Vault {
            token = token == null || token.isBlank() ? null : token;
            roleId = roleId == null || roleId.isBlank() ? null : roleId;
            secretId = secretId == null || secretId.isBlank() ? null : secretId;
            approlePath = approlePath == null || approlePath.isBlank() ? "approle" : approlePath;
            transitPath = transitPath == null || transitPath.isBlank() ? "transit" : transitPath;
            keyName = keyName == null || keyName.isBlank() ? "toolgate" : keyName;
            namespace = namespace == null || namespace.isBlank() ? null : namespace;
            timeout = timeout == null ? Duration.ofSeconds(5) : timeout;
        }

        @Override
        public String toString() {
            return "Vault[address=" + address + ", token=<hidden>, roleId=" + (roleId == null ? "-" : "<set>")
                    + ", transitPath=" + transitPath + ", keyName=" + keyName + "]";
        }
    }

    /**
     * Data provenance and the Rule of Two. {@code labels} says which tools return untrusted or
     * private data and which send data out; {@code approvalTtl} is how long a held call waits for a
     * person, and how long an approval stays usable; sessions idle longer than
     * {@code sessionIdleTimeout} are forgotten. {@code allowSelfApproval} (off by default) lets the
     * owner of an agent approve that agent's held calls.
     */
    public record Policy(PolicyMode ruleOfTwo, Duration approvalTtl, Duration sessionIdleTimeout,
                         @Valid List<LabelRule> labels, Boolean allowSelfApproval) {

        public Policy(PolicyMode ruleOfTwo, Duration approvalTtl, Duration sessionIdleTimeout, List<LabelRule> labels) {
            this(ruleOfTwo, approvalTtl, sessionIdleTimeout, labels, null);
        }

        @ConstructorBinding
        public Policy {
            // Separation of duties: by default nobody approves a call made by an agent they own.
            allowSelfApproval = allowSelfApproval != null && allowSelfApproval;
            ruleOfTwo = ruleOfTwo == null ? PolicyMode.STRICT : ruleOfTwo;
            approvalTtl = approvalTtl == null ? Duration.ofMinutes(15) : approvalTtl;
            sessionIdleTimeout = sessionIdleTimeout == null ? Duration.ofHours(1) : sessionIdleTimeout;
            labels = labels == null ? List.of() : List.copyOf(labels);
        }
    }

    /**
     * Labels for one tool, or for every tool on the upstream when {@code tool} is {@code *}.
     * {@code unless} describes calls the rule leaves alone, such as reading a public repository
     * with a tool that can also read private ones. See {@code LabelException} for how strict it is.
     */
    public record LabelRule(@NotBlank String upstream, String tool, @NotEmpty Set<DataLabel> labels,
                            @Valid List<KnownArgument> unless) {

        public LabelRule(String upstream, String tool, Set<DataLabel> labels) {
            this(upstream, tool, labels, null);
        }

        @ConstructorBinding
        public LabelRule {
            tool = tool == null || tool.isBlank() ? "*" : tool;
            labels = labels == null ? Set.of() : Set.copyOf(labels);
            unless = unless == null ? List.of() : List.copyOf(unless);
            if (!unless.isEmpty() && unless.stream().allMatch(a -> a.values().isEmpty())) {
                throw new IllegalArgumentException("toolgate.policy.labels: 'unless' on " + upstream + "/" + tool
                        + " needs at least one argument with values, or the label would never apply");
            }
        }
    }

    /**
     * One argument of a call: the exact values it may have, or any plain value when {@code values}
     * is left out. A list that is there but empty, such as an unset environment variable, is refused:
     * read as "any value" it would make every repository public.
     */
    public record KnownArgument(@NotBlank String argument, Set<String> values) {

        public KnownArgument {
            if (values != null && (values.isEmpty() || values.stream().anyMatch(String::isBlank))) {
                throw new IllegalArgumentException("toolgate.policy.labels: 'unless' has an empty value for the argument "
                        + argument + ". List the exact values, or leave 'values' out to allow any plain value");
            }
            values = values == null ? Set.of() : Set.copyOf(values);
        }
    }
}
