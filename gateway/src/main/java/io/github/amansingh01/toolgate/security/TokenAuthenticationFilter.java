package io.github.amansingh01.toolgate.security;

import io.github.amansingh01.toolgate.accounts.Account;
import io.github.amansingh01.toolgate.accounts.AccountService;
import io.github.amansingh01.toolgate.accounts.PeopleSso;
import io.github.amansingh01.toolgate.agents.AgentOAuth;
import io.github.amansingh01.toolgate.agents.AgentPrincipal;
import io.github.amansingh01.toolgate.agents.AgentService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Optional;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Signs requests in from {@code Authorization: Bearer <token>}:
 * <ul>
 *   <li>a person's token ({@code tg_…}) gets their account's role, for the admin API, until it expires;</li>
 *   <li>a single sign-on JWT from the company's identity provider, when configured, does the same;</li>
 *   <li>an agent's token ({@code tga_…}) gets ROLE_AGENT, for {@code /mcp} only;</li>
 *   <li>a JWT access token, when OAuth for agents is configured, gets ROLE_AGENT if it is valid
 *       and its client id belongs to an agent;</li>
 *   <li>the optional metrics key, compared in constant time, gets ROLE_METRICS.</li>
 * </ul>
 * A disabled account's or agent's token is refused.
 */
public class TokenAuthenticationFilter extends OncePerRequestFilter {

    /** The v0.1 and v0.2 header. Requests that still send it are told what replaced it. */
    public static final String LEGACY_HEADER = "X-Admin-Key";
    static final String LEGACY_ATTRIBUTE = TokenAuthenticationFilter.class.getName() + ".legacy";
    static final String EXPIRED_ATTRIBUTE = TokenAuthenticationFilter.class.getName() + ".expired";
    private static final String BEARER = "Bearer ";
    private static final List<GrantedAuthority> AGENT = List.of(new SimpleGrantedAuthority("ROLE_AGENT"));

    private final AccountService accounts;
    private final AgentService agents;
    private final AgentOAuth agentOAuth;
    private final PeopleSso sso;
    private final byte[] metricsKey;

    public TokenAuthenticationFilter(AccountService accounts, AgentService agents, AgentOAuth agentOAuth, PeopleSso sso,
                                     String metricsKey) {
        this.accounts = accounts;
        this.sso = sso;
        this.agents = agents;
        this.agentOAuth = agentOAuth;
        this.metricsKey = metricsKey == null ? null : metricsKey.getBytes(StandardCharsets.UTF_8);
        if (metricsKey != null && (metricsKey.startsWith(AccountService.TOKEN_PREFIX)
                || metricsKey.startsWith(AgentService.TOKEN_PREFIX))) {
            throw new IllegalStateException("the metrics key must not look like a person's or an agent's token");
        }
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String authorization = request.getHeader("Authorization");
        if (authorization != null && authorization.regionMatches(true, 0, BEARER, 0, BEARER.length())) {
            String token = authorization.substring(BEARER.length()).trim();
            if (token.startsWith(AccountService.TOKEN_PREFIX)) {
                Optional<Account> account = accounts.authenticate(token);
                account.ifPresent(a -> authenticate(a.getUsername(), a.getRole().authorities()));
                if (account.isEmpty()) {
                    accounts.expiredAt(token).ifPresent(at -> request.setAttribute(EXPIRED_ATTRIBUTE, at));
                }
            } else if (token.startsWith(AgentService.TOKEN_PREFIX)) {
                agents.authenticate(token).ifPresent(TokenAuthenticationFilter::authenticateAgent);
            } else if (metricsKey != null && MessageDigest.isEqual(metricsKey, token.getBytes(StandardCharsets.UTF_8))) {
                authenticate("metrics", List.of(new SimpleGrantedAuthority("ROLE_METRICS")));
            } else if (looksLikeJwt(token)) {
                // A person's single sign-on token and an agent's access token carry different
                // audiences, so at most one of these accepts a given token.
                Optional<Account> person = sso.enabled() ? sso.authenticate(token) : Optional.empty();
                if (person.isPresent()) {
                    authenticate(person.get().getUsername(), person.get().getRole().authorities());
                } else if (agentOAuth.enabled()) {
                    agentOAuth.authenticate(token).ifPresent(TokenAuthenticationFilter::authenticateAgent);
                }
            }
        } else if (request.getHeader(LEGACY_HEADER) != null) {
            request.setAttribute(LEGACY_ATTRIBUTE, Boolean.TRUE);
        }
        chain.doFilter(request, response);
    }

    static boolean looksLikeJwt(String token) {
        return token.length() < 8192 && token.chars().filter(c -> c == '.').count() == 2;
    }

    private static void authenticateAgent(AgentPrincipal agent) {
        var auth = new UsernamePasswordAuthenticationToken(agent, null, AGENT);
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    private static void authenticate(String principal, List<? extends GrantedAuthority> authorities) {
        var auth = new UsernamePasswordAuthenticationToken(principal, null, authorities);
        SecurityContextHolder.getContext().setAuthentication(auth);
    }
}
