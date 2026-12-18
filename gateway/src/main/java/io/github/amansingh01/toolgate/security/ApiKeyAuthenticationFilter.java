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
 * the optional approver key gets ROLE_APPROVER, which can only decide held calls. Comparisons are
 * constant time, so response timing doesn't leak how much of a guessed key was right.
 */
public class ApiKeyAuthenticationFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Admin-Key";

    private final byte[] adminKey;
    private final byte[] approverKey;

    public ApiKeyAuthenticationFilter(String apiKey, String approverKey) {
        this.adminKey = apiKey.getBytes(StandardCharsets.UTF_8);
        this.approverKey = approverKey == null || approverKey.isBlank()
                ? null : approverKey.getBytes(StandardCharsets.UTF_8);
        if (this.approverKey != null && MessageDigest.isEqual(this.adminKey, this.approverKey)) {
            throw new IllegalStateException("the approver key must differ from the admin key");
        }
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
        }
        chain.doFilter(request, response);
    }

    private static void authenticate(String principal, String role) {
        var auth = new UsernamePasswordAuthenticationToken(principal, null,
                List.of(new SimpleGrantedAuthority(role)));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }
}
