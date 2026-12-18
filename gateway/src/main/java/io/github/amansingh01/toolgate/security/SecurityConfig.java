package io.github.amansingh01.toolgate.security;

import io.github.amansingh01.toolgate.config.ToolgateProperties;
import jakarta.servlet.DispatcherType;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
public class SecurityConfig {

    @Bean
    SecurityFilterChain filterChain(HttpSecurity http, ToolgateProperties properties) throws Exception {
        return http
                // Stateless JSON APIs with header-based auth: no cookies, so CSRF protection does not apply.
                .csrf(csrf -> csrf.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .httpBasic(basic -> basic.disable())
                .formLogin(form -> form.disable())
                .addFilterBefore(new ApiKeyAuthenticationFilter(properties.admin().apiKey(),
                                properties.admin().approverKey(), properties.admin().metricsKey()),
                        UsernamePasswordAuthenticationFilter.class)
                .authorizeHttpRequests(auth -> auth
                        // Let a 403 reach the client as a 403, not as a 401 from the error page.
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        // OWASP API5: an approver can decide held calls and nothing else.
                        .requestMatchers("/admin/approvals", "/admin/approvals/**").hasAnyRole("ADMIN", "APPROVER")
                        .requestMatchers("/admin/**").hasRole("ADMIN")
                        .requestMatchers("/mcp/**").permitAll()
                        .requestMatchers("/actuator/health", "/actuator/info").permitAll()
                        .requestMatchers("/actuator/prometheus").hasAnyRole("ADMIN", "METRICS")
                        .anyRequest().denyAll())
                .exceptionHandling(e -> e.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
                .build();
    }
}
