package io.github.amansingh01.toolgate.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Everything toolgate needs to know at startup: which MCP servers sit behind it,
 * how strict pinning is, what the audit log keeps and how admins authenticate.
 */
@Validated
@ConfigurationProperties(prefix = "toolgate")
public record ToolgateProperties(
        @Valid Map<String, Upstream> upstreams,
        @Valid @NotNull Pinning pinning,
        @Valid @NotNull Audit audit,
        @Valid @NotNull Admin admin) {

    public ToolgateProperties {
        upstreams = upstreams == null ? Map.of() : Map.copyOf(new LinkedHashMap<>(upstreams));
    }

    /** One MCP server reachable through toolgate at {@code /mcp/{name}}. */
    public record Upstream(
            @NotNull URI url,
            Map<String, String> headers,
            Duration timeout) {

        public Upstream {
            headers = headers == null ? Map.of() : Map.copyOf(headers);
            timeout = timeout == null ? Duration.ofSeconds(30) : timeout;
        }
    }

    public record Pinning(@NotNull PinMode mode) {
    }

    public enum PinMode {
        /** Pin a tool the first time it is seen and let it through. Later changes are still blocked. */
        TRUST_ON_FIRST_USE,
        /** Hide and block every new tool until an admin approves it. */
        REQUIRE_APPROVAL
    }

    public record Audit(boolean storeArguments, int maxArgumentChars) {

        public Audit {
            maxArgumentChars = maxArgumentChars <= 0 ? 4096 : maxArgumentChars;
        }
    }

    public record Admin(@NotBlank String apiKey) {
    }
}
