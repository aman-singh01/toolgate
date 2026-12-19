package io.github.amansingh01.toolgate.accounts;

import io.github.amansingh01.toolgate.agents.AgentOAuth;
import io.github.amansingh01.toolgate.config.ToolgateProperties;
import io.github.amansingh01.toolgate.config.ToolgateProperties.Oidc;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.stereotype.Component;

/**
 * Single sign-on for people. A person sends a JWT from the company's OpenID Connect provider (for
 * example the ID token their CLI or browser login got from Google, Okta, Entra ID or Keycloak).
 * toolgate checks its signature against the provider's published keys, the issuer, the expiry and
 * that it was issued for toolgate, then signs the person in to their account.
 */
@Component
public class PeopleSso {

    private static final Logger log = LoggerFactory.getLogger(PeopleSso.class);

    private final Oidc config;
    private final AccountService accounts;
    private volatile JwtDecoder decoder;

    public PeopleSso(ToolgateProperties properties, AccountService accounts) {
        this.config = properties.auth().oidc();
        this.accounts = accounts;
    }

    public boolean enabled() {
        return config.enabled();
    }

    /** The account a valid single sign-on token signs in, if any. */
    public Optional<Account> authenticate(String token) {
        if (!config.enabled()) {
            return Optional.empty();
        }
        Jwt jwt;
        try {
            jwt = decoder().decode(token);
        } catch (JwtException | IllegalArgumentException | IllegalStateException e) {
            log.debug("refused a single sign-on token: {}", e.getMessage());
            return Optional.empty();
        }
        String username = jwt.getClaimAsString(config.usernameClaim());
        if (username == null || username.isBlank()) {
            return Optional.empty();
        }
        if ("email".equals(config.usernameClaim()) && Boolean.FALSE.equals(jwt.getClaimAsBoolean("email_verified"))) {
            // Anyone can type an address into some providers; only a verified one names a person.
            return Optional.empty();
        }
        return accounts.signInWithSso(username.toLowerCase(Locale.ROOT), roleFor(groups(jwt)),
                config.rolesFromGroups(), config.autoCreate());
    }

    /** The highest role any of the person's groups gives, or null. */
    Role roleFor(Collection<String> groups) {
        if (groups.stream().anyMatch(config.adminGroups()::contains)) {
            return Role.ADMIN;
        }
        if (groups.stream().anyMatch(config.approverGroups()::contains)) {
            return Role.APPROVER;
        }
        if (groups.stream().anyMatch(config.viewerGroups()::contains)) {
            return Role.VIEWER;
        }
        return null;
    }

    private List<String> groups(Jwt jwt) {
        Object value = jwt.getClaims().get(config.groupsClaim());
        if (value instanceof Collection<?> list) {
            return list.stream().map(String::valueOf).toList();
        }
        if (value instanceof String text) {
            return List.of(text.split("[ ,]+"));
        }
        return List.of();
    }

    private JwtDecoder decoder() {
        JwtDecoder d = decoder;
        if (d == null) {
            synchronized (this) {
                d = decoder;
                if (d == null) {
                    d = AgentOAuth.build(config.issuer(), config.jwkSetUri() == null ? null : config.jwkSetUri().toString(),
                            List.of(config.audience()));
                    decoder = d;
                }
            }
        }
        return d;
    }
}
