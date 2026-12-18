package io.github.amansingh01.toolgate.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authenticates admin requests by the {@code X-Admin-Key} header. The admin key gets ROLE_ADMIN;
 * the optional approver key gets ROLE_APPROVER, which can only decide held calls. The optional
 * metrics key, sent as a bearer token because that is what Prometheus sends, gets ROLE_METRICS,
 * which can only read the metrics endpoint. Comparisons are constant time, so response timing
 * doesn't leak how much of a guessed key was right.
 */
public class ApiKeyAuthenticationFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Admin-Key";
    private static final String BEARER = "Bearer ";

    private final byte[] adminKey;
    private final byte[] approverKey;
    private final byte[] metricsKey;

    public ApiKeyAuthenticationFilter(String apiKey, String approverKey) {
        this(apiKey, approverKey, null);
    }

    public ApiKeyAuthenticationFilter(String apiKey, String approverKey, String metricsKey) {
        this.adminKey = apiKey.getBytes(StandardCharsets.UTF_8);
        this.approverKey = optional(approverKey);
        this.metricsKey = optional(metricsKey);
        if (this.approverKey != null && MessageDigest.isEqual(this.adminKey, this.approverKey)) {
            throw new IllegalStateException("the approver key must differ from the admin key");
        }
        if (this.metricsKey != null && (MessageDigest.isEqual(this.adminKey, this.metricsKey)
                || (this.approverKey != null && MessageDigest.isEqual(this.approverKey, this.metricsKey)))) {
            throw new IllegalStateException("the metrics key must differ from the admin and approver keys");
        }
    }

    private static byte[] optional(String key) {
        return key == null || key.isBlank() ? null : key.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String provided = request.getHeader(HEADER);
        if (provided != null) {
            byte[] given = provided.getBytes(StandardCharsets.UTF_8);
            if (MessageDigest.isEqual(adminKey, given)) {
                authenticate("admin", "ROLE_ADMIN");
            } else if (approverKey != null && MessageDigest.isEqual(approverKey, given)) {
                authenticate("approver", "ROLE_APPROVER");
            }
        } else if (metricsKey != null) {
            String authorization = request.getHeader("Authorization");
            if (authorization != null && authorization.regionMatches(true, 0, BEARER, 0, BEARER.length())) {
                byte[] given = authorization.substring(BEARER.length()).trim().getBytes(StandardCharsets.UTF_8);
                if (MessageDigest.isEqual(metricsKey, given)) {
                    authenticate("metrics", "ROLE_METRICS");
                }
            }
        }
        chain.doFilter(request, response);
    }

    private static void authenticate(String principal, String role) {
        var auth = new UsernamePasswordAuthenticationToken(principal, null,
                List.of(new SimpleGrantedAuthority(role)));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }
}
