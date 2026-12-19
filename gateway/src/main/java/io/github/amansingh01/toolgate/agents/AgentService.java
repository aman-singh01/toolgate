package io.github.amansingh01.toolgate.agents;

import io.github.amansingh01.toolgate.accounts.AccountRepository;
import io.github.amansingh01.toolgate.accounts.AccountService;
import io.github.amansingh01.toolgate.config.ToolgateProperties;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.regex.Pattern;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Agents and their tokens. A token looks like {@code tga_} followed by 43 characters, is shown
 * once when it is issued and is stored only as its SHA-256 hash.
 *
 * <p>Every MCP request signs in, so a signed-in agent is remembered for {@code cacheTtl} (two
 * seconds by default) rather than read from the database each time. A change made on this
 * instance (a disabled agent, new rules) applies at once; another instance picks it up within
 * {@code cacheTtl}.
 */
@Service
public class AgentService {

    public static final String TOKEN_PREFIX = "tga_";
    static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9._-]{1,63}");
    static final int MIN_BOOTSTRAP_TOKEN = 24;
    private static final Duration TOUCH_EVERY = Duration.ofMinutes(1);
    private static final int MAX_CACHED = 10_000;

    /** A token just issued. It is in this object and nowhere else: show it once. */
    public record Issued(AgentAccount agent, String token) {

        @Override
        public String toString() {
            return "Issued[agent=" + agent.getName() + ", token=<hidden>]";
        }
    }

    /** What an admin sends to create an agent or change one. Null fields are left as they are. */
    public record Changes(String displayName, String owner, AgentRules rules, String oauthClientId) {
    }

    private record Cached(Optional<AgentPrincipal> principal, long agentId, long expiresAt) {
    }

    private final AgentRepository agents;
    private final AccountRepository accounts;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final long cacheTtlNanos;
    private final SecureRandom random = new SecureRandom();
    private final ConcurrentMap<String, Cached> cache = new ConcurrentHashMap<>();

    public AgentService(AgentRepository agents, AccountRepository accounts, TransactionTemplate tx, Clock clock,
                        ToolgateProperties properties) {
        this.agents = agents;
        this.accounts = accounts;
        this.tx = tx;
        this.clock = clock;
        this.cacheTtlNanos = properties.agents().cacheTtl().toNanos();
    }

    /** The enabled agent a toolgate agent token belongs to, if any. */
    public Optional<AgentPrincipal> authenticate(String token) {
        if (token == null || !token.startsWith(TOKEN_PREFIX) || token.length() > 200) {
            return Optional.empty();
        }
        return cached("t:" + AccountService.hash(token),
                () -> agents.findByTokenHash(AccountService.hash(token)), "token");
    }

    /** The enabled agent registered for an OAuth client id, if any. */
    public Optional<AgentPrincipal> byOAuthClient(String clientId) {
        if (clientId == null || clientId.isBlank() || clientId.length() > 255) {
            return Optional.empty();
        }
        return cached("o:" + clientId, () -> agents.findByOauthClientId(clientId), "oauth");
    }

    private Optional<AgentPrincipal> cached(String key, java.util.function.Supplier<Optional<AgentAccount>> load,
                                            String signIn) {
        long now = System.nanoTime();
        Cached hit = cache.get(key);
        if (hit != null && now - hit.expiresAt() < 0) {
            return hit.principal();
        }
        Optional<AgentAccount> found = load.get().filter(AgentAccount::isEnabled);
        found.ifPresent(this::touch);
        if (cache.size() > MAX_CACHED) {
            cache.clear();
        }
        cache.put(key, new Cached(found.map(a -> a.principal(signIn)), found.map(AgentAccount::getId).orElse(-1L),
                now + cacheTtlNanos));
        return found.map(a -> a.principal(signIn));
    }

    private void touch(AgentAccount agent) {
        Instant now = clock.instant();
        if (agent.getLastUsedAt() == null || agent.getLastUsedAt().isBefore(now.minus(TOUCH_EVERY))) {
            agents.touch(agent.getId(), now, now.minus(TOUCH_EVERY));
        }
    }

    public List<AgentAccount> list() {
        return agents.findAllByOrderByNameAsc();
    }

    public List<AgentAccount> ownedBy(String owner) {
        return agents.findByOwnerOrderByNameAsc(owner);
    }

    public AgentAccount get(String name) {
        return agents.findByName(normalise(name))
                .orElseThrow(() -> new NoSuchElementException("no agent '" + name + "'"));
    }

    /**
     * Creates an agent. It gets a token unless it signs in only with OAuth ({@code withToken}
     * false and an OAuth client id given).
     */
    public Issued create(String name, Changes changes, boolean withToken, String by) {
        String agentName = normalise(name);
        if (!NAME.matcher(agentName).matches()) {
            throw new IllegalArgumentException("name must be 2 to 64 lower-case letters, digits or . _ - "
                    + "and start with a letter or digit");
        }
        String owner = normalise(changes.owner() == null || changes.owner().isBlank() ? by : changes.owner());
        checkOwner(owner);
        String clientId = blankToNull(changes.oauthClientId());
        if (!withToken && clientId == null) {
            throw new IllegalArgumentException("an agent needs a token, an OAuth client id, or both");
        }
        checkDisplayName(changes.displayName());
        AgentRules rules = changes.rules() == null ? new AgentRules(List.of(), List.of("*"), null) : changes.rules();
        String token = withToken ? newToken() : null;
        try {
            AgentAccount agent = tx.execute(status -> {
                AgentAccount a = new AgentAccount(agentName, changes.displayName(), owner, rules, clientId,
                        clock.instant(), by);
                if (token != null) {
                    a.newToken(AccountService.hash(token), AccountService.hint(token), clock.instant());
                }
                return agents.saveAndFlush(a);
            });
            cache.clear();
            return new Issued(agent, token);
        } catch (DataIntegrityViolationException e) {
            throw new AgentConflictException("an agent called '" + agentName + "' or with that OAuth client id "
                    + "already exists");
        }
    }

    public AgentAccount change(String name, Changes changes) {
        if (changes.owner() != null) {
            checkOwner(changes.owner());
        }
        checkDisplayName(changes.displayName());
        try {
            AgentAccount agent = tx.execute(status -> {
                AgentAccount a = get(name);
                if (changes.rules() != null) {
                    a.rules(changes.rules());
                }
                if (changes.owner() != null) {
                    a.owner(normalise(changes.owner()));
                }
                if (changes.oauthClientId() != null) {
                    a.oauthClientId(blankToNull(changes.oauthClientId()));
                }
                return agents.saveAndFlush(a);
            });
            cache.clear();
            return agent;
        } catch (DataIntegrityViolationException e) {
            throw new AgentConflictException("another agent already uses that OAuth client id");
        }
    }

    /** Issues a new token; the old one stops working at once on this instance. */
    public Issued newToken(String name) {
        String token = newToken();
        AgentAccount agent = tx.execute(status -> {
            AgentAccount a = get(name);
            a.newToken(AccountService.hash(token), AccountService.hint(token), clock.instant());
            return agents.saveAndFlush(a);
        });
        cache.clear();
        return new Issued(agent, token);
    }

    public AgentAccount disable(String name, String by) {
        AgentAccount agent = tx.execute(status -> {
            AgentAccount a = get(name);
            a.disable(by, clock.instant());
            return agents.saveAndFlush(a);
        });
        cache.clear();
        return agent;
    }

    public AgentAccount enable(String name) {
        AgentAccount agent = tx.execute(status -> {
            AgentAccount a = get(name);
            a.enable();
            return agents.saveAndFlush(a);
        });
        cache.clear();
        return agent;
    }

    /**
     * Creates the bootstrap agent from a token the operator chose, unless an agent with that name
     * already exists. It may use every server and tool, so it suits a first run or a single
     * trusted agent; give every other agent its own account and rules.
     *
     * @return true if the agent was created now
     */
    public boolean bootstrap(String name, String owner, String token) {
        String agentName = normalise(name);
        if (!NAME.matcher(agentName).matches()) {
            throw new IllegalArgumentException("the bootstrap agent's name is not valid: " + name);
        }
        if (token.length() < MIN_BOOTSTRAP_TOKEN || !token.startsWith(TOKEN_PREFIX)) {
            throw new IllegalArgumentException("the bootstrap agent token must start with " + TOKEN_PREFIX
                    + " and be at least " + MIN_BOOTSTRAP_TOKEN + " characters long; generate one with: "
                    + "echo tga_$(openssl rand -hex 24)");
        }
        boolean created = agents.insertBootstrapAgent(agentName, owner, AccountService.hash(token),
                AccountService.hint(token), clock.instant()) == 1;
        cache.clear();
        return created;
    }

    private void checkOwner(String owner) {
        if (accounts.findByUsername(owner.trim().toLowerCase(Locale.ROOT)).isEmpty()) {
            throw new IllegalArgumentException("owner '" + owner + "' is not a toolgate account; "
                    + "an agent's owner is the person responsible for it");
        }
    }

    private static void checkDisplayName(String displayName) {
        if (displayName != null && displayName.length() > 200) {
            throw new IllegalArgumentException("displayName is longer than 200 characters");
        }
    }

    private String newToken() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return TOKEN_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String blankToNull(String text) {
        return text == null || text.isBlank() ? null : text.strip();
    }

    private static String normalise(String name) {
        return name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
    }
}
