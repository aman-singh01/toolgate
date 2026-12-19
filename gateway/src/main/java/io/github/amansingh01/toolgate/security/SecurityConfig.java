package io.github.amansingh01.toolgate.security;

import io.github.amansingh01.toolgate.accounts.AccountService;
import io.github.amansingh01.toolgate.config.ToolgateProperties;
import jakarta.servlet.DispatcherType;
import java.nio.charset.StandardCharsets;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/**
 * Who may call what. Roles include the ones below them (see {@link io.github.amansingh01.toolgate.accounts.Role}):
 * a viewer reads, an approver also decides held calls, an admin does everything else. Anything not
 * listed here is denied.
 */
@Configuration
public class SecurityConfig {

    @Bean
    SecurityFilterChain filterChain(HttpSecurity http, ToolgateProperties properties, AccountService accounts)
            throws Exception {
        return http
                // Stateless JSON APIs with header-based auth: no cookies, so CSRF protection does not apply.
                .csrf(csrf -> csrf.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .httpBasic(basic -> basic.disable())
                .formLogin(form -> form.disable())
                .addFilterBefore(new TokenAuthenticationFilter(accounts, properties.auth().metricsKey()),
                        UsernamePasswordAuthenticationFilter.class)
                .authorizeHttpRequests(auth -> auth
                        // Let a 403 reach the client as a 403, not as a 401 from the error page.
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers("/admin/me", "/admin/me/**").hasRole("VIEWER")
                        // OWASP API5: deciding a held call takes an approver; reading takes a viewer.
                        .requestMatchers(HttpMethod.POST, "/admin/approvals/*/approve", "/admin/approvals/*/deny")
                                .hasRole("APPROVER")
                        .requestMatchers(HttpMethod.GET, "/admin/approvals", "/admin/approvals/**", "/admin/pins",
                                "/admin/pins/**", "/admin/audit", "/admin/sessions", "/admin/sessions/**").hasRole("VIEWER")
                        // Secrets, pin reviews and accounts.
                        .requestMatchers("/admin/**").hasRole("ADMIN")
                        .requestMatchers("/mcp/**").permitAll()
                        .requestMatchers("/actuator/health", "/actuator/info").permitAll()
                        .requestMatchers("/actuator/prometheus").hasAnyRole("ADMIN", "METRICS")
                        .anyRequest().denyAll())
                .exceptionHandling(e -> e.authenticationEntryPoint(unauthorized()))
                .build();
    }

    /** A 401 that says what to send, and what replaced the old shared keys if those were sent. */
    private static AuthenticationEntryPoint unauthorized() {
        return (request, response, exception) -> {
            boolean legacy = request.getAttribute(TokenAuthenticationFilter.LEGACY_ATTRIBUTE) != null;
            String message = legacy
                    ? "X-Admin-Key was replaced by personal accounts in toolgate 0.3: send Authorization: Bearer <your token>"
                    : "send Authorization: Bearer <your toolgate token>";
            response.setStatus(401);
            response.setHeader("WWW-Authenticate", "Bearer realm=\"toolgate\"");
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.getWriter().write("{\"error\":\"" + message + "\"}");
        };
    }
}
