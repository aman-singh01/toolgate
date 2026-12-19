package io.github.amansingh01.toolgate.agents;

import io.github.amansingh01.toolgate.config.ToolgateProperties;
import io.github.amansingh01.toolgate.config.ToolgateProperties.OAuth;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtDecoders;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Component;

/**
 * Signs agents in with OAuth access tokens, as the MCP authorization spec describes. toolgate is
 * the resource server: it accepts a signed JWT from the configured issuer whose audience includes
 * toolgate's own MCP address (so a token minted for some other service is refused), that has not
 * expired, and whose client id belongs to an enabled agent.
 */
@Component
public class AgentOAuth {

    private static final Logger log = LoggerFactory.getLogger(AgentOAuth.class);

    private final OAuth config;
    private final AgentService agents;
    private volatile JwtDecoder decoder;

    public AgentOAuth(ToolgateProperties properties, AgentService agents) {
        this.config = properties.agents().oauth();
        this.agents = agents;
    }

    public boolean enabled() {
        return config.enabled();
    }

    public OAuth config() {
        return config;
    }

    /** The agent a JWT access token signs in, if the token is valid and its client is registered. */
    public Optional<AgentPrincipal> authenticate(String token) {
        if (!config.enabled()) {
            return Optional.empty();
        }
        Jwt jwt;
        try {
            jwt = decoder().decode(token);
        } catch (JwtException | IllegalArgumentException | IllegalStateException e) {
            log.debug("refused an agent access token: {}", e.getMessage());
            return Optional.empty();
        }
        return agents.byOAuthClient(clientId(jwt, config.clientIdClaim()));
    }

    static String clientId(Jwt jwt, String claim) {
        for (String name : List.of(claim, "client_id", "azp", "sub")) {
            String value = jwt.getClaimAsString(name);
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    /** Built on first use, so toolgate can start before the authorization server is reachable. */
    private JwtDecoder decoder() {
        JwtDecoder d = decoder;
        if (d == null) {
            synchronized (this) {
                d = decoder;
                if (d == null) {
                    d = build(config.issuer(), config.jwkSetUri() == null ? null : config.jwkSetUri().toString(),
                            List.of(config.resource()));
                    decoder = d;
                }
            }
        }
        return d;
    }

    /**
     * A decoder that checks the signature against the issuer's keys, the issuer, the expiry and
     * the audience. Shared with single sign-on for people.
     */
    public static JwtDecoder build(String issuer, String jwkSetUri, List<String> audiences) {
        NimbusJwtDecoder decoder = jwkSetUri != null
                ? NimbusJwtDecoder.withJwkSetUri(jwkSetUri).build()
                : (NimbusJwtDecoder) JwtDecoders.fromIssuerLocation(issuer);
        OAuth2TokenValidator<Jwt> audience = jwt -> {
            List<String> aud = jwt.getAudience();
            if (aud != null && aud.stream().anyMatch(audiences::contains)) {
                return OAuth2TokenValidatorResult.success();
            }
            return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token",
                    "the token's audience does not include " + audiences, null));
        };
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(JwtValidators.createDefaultWithIssuer(issuer), audience));
        return decoder;
    }
}
