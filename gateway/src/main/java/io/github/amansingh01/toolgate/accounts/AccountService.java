package io.github.amansingh01.toolgate.accounts;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Personal accounts for the admin API. Each person gets a random token, shown once when it is
 * issued and stored only as its SHA-256 hash. Tokens look like {@code tg_} followed by 43
 * characters, so they are easy to spot in a leaked log and easy for secret scanners to match.
 */
@Service
public class AccountService {

    public static final String TOKEN_PREFIX = "tg_";
    static final Pattern USERNAME = Pattern.compile("[a-z0-9][a-z0-9._@+-]{1,63}");
    /** Shortest bootstrap token accepted; generated tokens are 46 characters. */
    static final int MIN_BOOTSTRAP_TOKEN = 24;
    private static final Duration TOUCH_EVERY = Duration.ofMinutes(1);

    /** A token just issued. It is in this object and nowhere else: show it once. */
    public record Issued(Account account, String token) {

        @Override
        public String toString() {
            return "Issued[account=" + account.getUsername() + ", token=<hidden>]";
        }
    }

    private final AccountRepository accounts;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final Duration lifetime;
    private final SecureRandom random = new SecureRandom();

    public AccountService(AccountRepository accounts, TransactionTemplate tx, Clock clock,
                          io.github.amansingh01.toolgate.config.ToolgateProperties properties) {
        this.accounts = accounts;
        this.tx = tx;
        this.clock = clock;
        this.lifetime = properties.auth().tokenLifetime();
    }

    /** How long a new token lasts unless an admin asks for less. */
    public Duration tokenLifetime() {
        return lifetime;
    }

    /** The enabled account a token belongs to, if the token has not expired. */
    public Optional<Account> authenticate(String token) {
        if (token == null || !token.startsWith(TOKEN_PREFIX) || token.length() > 200) {
            return Optional.empty();
        }
        Instant now0 = clock.instant();
        Optional<Account> account = accounts.findByTokenHash(hash(token)).filter(Account::isEnabled)
                .filter(a -> now0.isBefore(a.tokenExpiresAt(lifetime)));
        account.ifPresent(a -> {
            Instant now = clock.instant();
            if (a.getLastUsedAt() == null || a.getLastUsedAt().isBefore(now.minus(TOUCH_EVERY))) {
                accounts.touch(a.getId(), now, now.minus(TOUCH_EVERY));
            }
        });
        return account;
    }

    /** When this token expired, if it belongs to an enabled account and has expired. */
    public Optional<Instant> expiredAt(String token) {
        if (token == null || !token.startsWith(TOKEN_PREFIX) || token.length() > 200) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        return accounts.findByTokenHash(hash(token)).filter(Account::isEnabled)
                .map(a -> a.tokenExpiresAt(lifetime)).filter(expiry -> !now.isBefore(expiry));
    }

    /**
     * Signs a person in through single sign-on. With roles from groups, {@code role} is what their
     * groups give them (null: none, so they are refused), the account follows it, and a new account
     * is made on first sign-in when {@code autoCreate} is on. Without, only an existing account can
     * sign in, with its own role. A disabled account is refused either way.
     */
    public Optional<Account> signInWithSso(String username, Role role, boolean rolesFromGroups, boolean autoCreate) {
        String name = normalise(username);
        if (!USERNAME.matcher(name).matches()) {
            return Optional.empty();
        }
        if (rolesFromGroups && role == null) {
            return Optional.empty();
        }
        Optional<Account> existing = accounts.findByUsername(name);
        if (existing.isPresent()) {
            Account a = existing.get();
            if (!a.isEnabled()) {
                return Optional.empty();
            }
            if (rolesFromGroups && a.getRole() != role) {
                try {
                    a = changeRole(name, role);
                } catch (AccountConflictException e) {
                    // The last admin keeps the role until another admin exists.
                }
            }
            touchSso(a);
            return Optional.of(a);
        }
        if (!rolesFromGroups || !autoCreate) {
            return Optional.empty();
        }
        try {
            Account created = tx.execute(status -> accounts.saveAndFlush(
                    new Account(name, null, role, null, null, clock.instant(), "toolgate:sso", null)));
            touchSso(created);
            return Optional.of(created);
        } catch (DataIntegrityViolationException e) {
            // Two first sign-ins at once: the other one made it.
            return accounts.findByUsername(name).filter(Account::isEnabled);
        }
    }

    private void touchSso(Account account) {
        Instant now = clock.instant();
        if (account.getLastSsoAt() == null || account.getLastSsoAt().isBefore(now.minus(TOUCH_EVERY))) {
            accounts.touchSso(account.getId(), now, now.minus(TOUCH_EVERY));
        }
    }

    public List<Account> list() {
        return accounts.findAllByOrderByUsernameAsc();
    }

    public Account get(String username) {
        return accounts.findByUsername(normalise(username))
                .orElseThrow(() -> new NoSuchElementException("no account '" + username + "'"));
    }

    public Issued create(String username, String displayName, Role role, String by) {
        return create(username, displayName, role, by, null);
    }

    /** @param tokenLifetime how long the token lasts; null for the default, never longer than it */
    public Issued create(String username, String displayName, Role role, String by, Duration tokenLifetime) {
        Duration life = checkLifetime(tokenLifetime);
        String name = normalise(username);
        if (!USERNAME.matcher(name).matches()) {
            throw new IllegalArgumentException("username must be 2 to 64 lower-case letters, digits or . _ - "
                    + "and start with a letter or digit");
        }
        if (role == null) {
            throw new IllegalArgumentException("role must be one of " + List.of(Role.values()));
        }
        if (displayName != null && displayName.length() > 200) {
            throw new IllegalArgumentException("displayName is longer than 200 characters");
        }
        String token = newToken();
        try {
            Account account = tx.execute(status -> accounts.saveAndFlush(
                    new Account(name, displayName, role, hash(token), hint(token), clock.instant(), by,
                            clock.instant().plus(life))));
            return new Issued(account, token);
        } catch (DataIntegrityViolationException e) {
            throw new AccountConflictException("an account called '" + name + "' already exists");
        }
    }

    /** Issues a new token; the old one stops working at once. */
    public Issued newToken(String username) {
        return newToken(username, null);
    }

    public Issued newToken(String username, Duration tokenLifetime) {
        Duration life = checkLifetime(tokenLifetime);
        String token = newToken();
        Account account = tx.execute(status -> {
            Account a = get(username);
            a.newToken(hash(token), hint(token), clock.instant(), clock.instant().plus(life));
            return accounts.saveAndFlush(a);
        });
        return new Issued(account, token);
    }

    public Account disable(String username, String by) {
        return tx.execute(status -> {
            Account a = get(username);
            if (a.isEnabled() && a.getRole() == Role.ADMIN && accounts.findByRoleAndEnabledTrue(Role.ADMIN).size() <= 1) {
                throw new AccountConflictException("'" + a.getUsername() + "' is the last enabled admin; "
                        + "make another admin first");
            }
            a.disable(by, clock.instant());
            return accounts.saveAndFlush(a);
        });
    }

    public Account enable(String username) {
        return tx.execute(status -> {
            Account a = get(username);
            a.enable();
            return accounts.saveAndFlush(a);
        });
    }

    public Account changeRole(String username, Role role) {
        if (role == null) {
            throw new IllegalArgumentException("role must be one of " + List.of(Role.values()));
        }
        return tx.execute(status -> {
            Account a = get(username);
            if (a.isEnabled() && a.getRole() == Role.ADMIN && role != Role.ADMIN
                    && accounts.findByRoleAndEnabledTrue(Role.ADMIN).size() <= 1) {
                throw new AccountConflictException("'" + a.getUsername() + "' is the last enabled admin; "
                        + "make another admin first");
            }
            a.role(role);
            return accounts.saveAndFlush(a);
        });
    }

    /**
     * Creates the first admin from a token the operator chose, unless an account with that name
     * already exists. Safe to run on every start and on several instances at once.
     *
     * @return true if the account was created now
     */
    public boolean bootstrapAdmin(String username, String token) {
        String name = normalise(username);
        if (!USERNAME.matcher(name).matches()) {
            throw new IllegalArgumentException("the bootstrap admin's username is not valid: " + username);
        }
        if (token.length() < MIN_BOOTSTRAP_TOKEN || !token.startsWith(TOKEN_PREFIX)) {
            throw new IllegalArgumentException("the bootstrap token must start with " + TOKEN_PREFIX + " and be at least "
                    + MIN_BOOTSTRAP_TOKEN + " characters long; generate one with: echo tg_$(openssl rand -hex 24)");
        }
        return accounts.insertBootstrapAdmin(name, hash(token), hint(token), clock.instant(),
                clock.instant().plus(lifetime)) == 1;
    }

    public boolean anyAccounts() {
        return accounts.count() > 0;
    }

    private Duration checkLifetime(Duration requested) {
        if (requested == null) {
            return lifetime;
        }
        if (requested.compareTo(Duration.ofSeconds(1)) < 0 || requested.compareTo(lifetime) > 0) {
            throw new IllegalArgumentException("tokenLifetime must be between 1 second and " + lifetime
                    + " (toolgate.auth.token-lifetime)");
        }
        return requested;
    }

    private String newToken() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return TOKEN_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** Enough of the token to tell two apart in a list, never enough to use. */
    public static String hint(String token) {
        return token.substring(0, Math.min(token.length(), TOKEN_PREFIX.length() + 4)) + "…";
    }

    public static String hash(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String normalise(String username) {
        return username == null ? "" : username.trim().toLowerCase(Locale.ROOT);
    }
}
