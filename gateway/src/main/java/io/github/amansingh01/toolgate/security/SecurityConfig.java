package io.github.amansingh01.toolgate.security;

import io.github.amansingh01.toolgate.accounts.AccountService;
import io.github.amansingh01.toolgate.accounts.PeopleSso;
import io.github.amansingh01.toolgate.agents.AgentOAuth;
import io.github.amansingh01.toolgate.agents.AgentService;
import io.github.amansingh01.toolgate.config.ToolgateProperties;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/**
 * Who may call what. People's roles include the ones below them (see
 * {@link io.github.amansingh01.toolgate.accounts.Role}): a viewer reads, an approver also decides
 * held calls, an admin does everything else. Agents (ROLE_AGENT) may use {@code /mcp} and nothing
 * else, and people may not use {@code /mcp}. Anything not listed here is denied.
 */
@Configuration
public class SecurityConfig {

    @Bean
    SecurityFilterChain filterChain(HttpSecurity http, ToolgateProperties properties, AccountService accounts,
                                    AgentService agents, AgentOAuth agentOAuth, PeopleSso sso) throws Exception {
        boolean agentsSignIn = properties.agents().requireSignIn();
        return http
                // Stateless JSON APIs with header-based auth: no cookies, so CSRF protection does not apply.
                .csrf(csrf -> csrf.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .httpBasic(basic -> basic.disable())
                .formLogin(form -> form.disable())
                .addFilterBefore(new TokenAuthenticationFilter(accounts, agents, agentOAuth, sso, properties.auth().metricsKey()),
                        UsernamePasswordAuthenticationFilter.class)
                .authorizeHttpRequests(auth -> {
                    // Let a 403 reach the client as a 403, not as a 401 from the error page.
                    auth.dispatcherTypeMatchers(DispatcherType.ERROR).permitAll();
                    auth.requestMatchers("/admin/me", "/admin/me/**").hasRole("VIEWER");
                    // OWASP API5: deciding a held call takes an approver; reading takes a viewer.
                    auth.requestMatchers(HttpMethod.POST, "/admin/approvals/*/approve", "/admin/approvals/*/deny")
                            .hasRole("APPROVER");
                    auth.requestMatchers(HttpMethod.GET, "/admin/approvals", "/admin/approvals/**", "/admin/pins",
                            "/admin/pins/**", "/admin/audit", "/admin/sessions", "/admin/sessions/**",
                            "/admin/agents", "/admin/agents/**", "/admin/servers").hasRole("VIEWER");
                    // Secrets, pin reviews, accounts and agents.
                    auth.requestMatchers("/admin/**").hasRole("ADMIN");
                    if (agentsSignIn) {
                        auth.requestMatchers("/mcp/**").hasRole("AGENT");
                    } else {
                        auth.requestMatchers("/mcp/**").permitAll();
                    }
                    // RFC 9728: tells an MCP client where to get an access token.
                    auth.requestMatchers(HttpMethod.GET, "/.well-known/oauth-protected-resource",
                            "/.well-known/oauth-protected-resource/**").permitAll();
                    auth.requestMatchers("/actuator/health", "/actuator/info").permitAll();
                    auth.requestMatchers("/actuator/prometheus").hasAnyRole("ADMIN", "METRICS");
                    auth.anyRequest().denyAll();
                })
                .exceptionHandling(e -> e.authenticationEntryPoint(unauthorized()).accessDeniedHandler(forbidden()))
                .build();
    }

    static boolean isMcp(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return path.equals("/mcp") || path.startsWith("/mcp/");
    }

    /**
     * A 401 that says what to send. For {@code /mcp} it also points the client at the protected
     * resource metadata, as the MCP authorization spec asks, so an OAuth-capable client can find the
     * authorization server on its own.
     */
    private static AuthenticationEntryPoint unauthorized() {
        return (request, response, exception) -> {
            String message;
            if (isMcp(request)) {
                message = "toolgate needs to know which agent this is: send Authorization: Bearer <agent token> "
                        + "(tga_...) or an OAuth access token";
                response.setHeader("WWW-Authenticate", "Bearer realm=\"toolgate\", resource_metadata=\""
                        + ProtectedResourceController.metadataUrl(request) + "\"");
            } else {
                boolean legacy = request.getAttribute(TokenAuthenticationFilter.LEGACY_ATTRIBUTE) != null;
                Object expired = request.getAttribute(TokenAuthenticationFilter.EXPIRED_ATTRIBUTE);
                message = expired != null
                        ? "your toolgate token expired at " + expired + "; ask an admin for a new one, or sign in "
                                + "with single sign-on if it is set up"
                        : legacy
                        ? "X-Admin-Key was replaced by personal accounts in toolgate 0.3: send Authorization: Bearer <your token>"
                        : "send Authorization: Bearer <your toolgate token>";
                response.setHeader("WWW-Authenticate", "Bearer realm=\"toolgate\"");
            }
            write(response, 401, message);
        };
    }

    private static AccessDeniedHandler forbidden() {
        return (request, response, exception) -> write(response, 403, isMcp(request)
                ? "only agents may use /mcp; sign in with an agent's token, not a person's"
                : "your role does not allow this");
    }

    private static void write(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("{\"error\":\"" + message.replace("\"", "'") + "\"}");
    }
}
