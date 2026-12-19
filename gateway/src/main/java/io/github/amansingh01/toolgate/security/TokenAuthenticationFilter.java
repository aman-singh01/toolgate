package io.github.amansingh01.toolgate.security;

import io.github.amansingh01.toolgate.accounts.Account;
import io.github.amansingh01.toolgate.accounts.AccountService;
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
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authenticates admin requests by {@code Authorization: Bearer <token>}. A personal token
 * ({@code tg_…}) is looked up by its hash and gets its account's role; a disabled account's token
 * is refused at once. The optional metrics key, compared in constant time, gets ROLE_METRICS,
 * which can only read the metrics endpoint.
 */
public class TokenAuthenticationFilter extends OncePerRequestFilter {

    /** The v0.1 and v0.2 header. Requests that still send it are told what replaced it. */
    public static final String LEGACY_HEADER = "X-Admin-Key";
    static final String LEGACY_ATTRIBUTE = TokenAuthenticationFilter.class.getName() + ".legacy";
    private static final String BEARER = "Bearer ";

    private final AccountService accounts;
    private final byte[] metricsKey;

    public TokenAuthenticationFilter(AccountService accounts, String metricsKey) {
        this.accounts = accounts;
        this.metricsKey = metricsKey == null ? null : metricsKey.getBytes(StandardCharsets.UTF_8);
        if (metricsKey != null && metricsKey.startsWith(AccountService.TOKEN_PREFIX)) {
            throw new IllegalStateException("the metrics key must not look like a personal token (" + AccountService.TOKEN_PREFIX + "…)");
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
            } else if (metricsKey != null && MessageDigest.isEqual(metricsKey, token.getBytes(StandardCharsets.UTF_8))) {
                authenticate("metrics", List.of(new SimpleGrantedAuthority("ROLE_METRICS")));
            }
        } else if (request.getHeader(LEGACY_HEADER) != null) {
            request.setAttribute(LEGACY_ATTRIBUTE, Boolean.TRUE);
        }
        chain.doFilter(request, response);
    }

    private static void authenticate(String principal, List<? extends org.springframework.security.core.GrantedAuthority> authorities) {
        var auth = new UsernamePasswordAuthenticationToken(principal, null, authorities);
        SecurityContextHolder.getContext().setAuthentication(auth);
    }
}
