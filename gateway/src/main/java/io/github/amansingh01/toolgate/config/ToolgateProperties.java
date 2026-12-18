package io.github.amansingh01.toolgate.config;

import io.github.amansingh01.toolgate.provenance.DataLabel;
import io.github.amansingh01.toolgate.provenance.PolicyMode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Everything toolgate needs to know at startup: which MCP servers sit behind it,
 * how strict pinning is, what the audit log keeps, how admins authenticate and how stored
 * secrets are encrypted.
 */
@Validated
@ConfigurationProperties(prefix = "toolgate")
public record ToolgateProperties(
        @Valid Map<String, Upstream> upstreams,
        @Valid @NotNull Pinning pinning,
        @Valid @NotNull Audit audit,
        @Valid @NotNull Admin admin,
        @Valid @NotNull Secrets secrets,
        @Valid Policy policy) {

    public ToolgateProperties {
        upstreams = upstreams == null ? Map.of() : Map.copyOf(new LinkedHashMap<>(upstreams));
        policy = policy == null ? new Policy(null, null, null, null) : policy;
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

    /**
     * {@code apiKey} can do everything under {@code /admin}. {@code approverKey} is optional and can
     * only list, approve and deny held tool calls, so the person who approves calls doesn't also
     * hold the keys to the secret store. {@code metricsKey} is optional too: sent as
     * {@code Authorization: Bearer <key>}, it can read {@code /actuator/prometheus} and nothing else,
     * so a Prometheus server never needs the admin key.
     */
    public record Admin(@NotBlank String apiKey, String approverKey, String metricsKey) {
    }

    /**
     * The secret store. {@code masterKey} is a base64-encoded 256-bit AES key that encrypts every
     * real credential at rest. {@code refreshInterval} is how often each instance reloads the store,
     * so several toolgate instances behind a load balancer agree within that window.
     */
    public record Secrets(@NotBlank String masterKey, Duration refreshInterval) {

        public Secrets {
            refreshInterval = refreshInterval == null ? Duration.ofSeconds(30) : refreshInterval;
        }
    }

    /**
     * Data provenance and the Rule of Two. {@code labels} says which tools return untrusted or
     * private data and which send data out; {@code approvalTtl} is how long a held call waits for a
     * person, and how long an approval stays usable; sessions idle longer than
     * {@code sessionIdleTimeout} are forgotten.
     */
    public record Policy(PolicyMode ruleOfTwo, Duration approvalTtl, Duration sessionIdleTimeout,
                         @Valid List<LabelRule> labels) {

        public Policy {
            ruleOfTwo = ruleOfTwo == null ? PolicyMode.STRICT : ruleOfTwo;
            approvalTtl = approvalTtl == null ? Duration.ofMinutes(15) : approvalTtl;
            sessionIdleTimeout = sessionIdleTimeout == null ? Duration.ofHours(1) : sessionIdleTimeout;
            labels = labels == null ? List.of() : List.copyOf(labels);
        }
    }

    /** Labels for one tool, or for every tool on the upstream when {@code tool} is {@code *}. */
    public record LabelRule(@NotBlank String upstream, String tool, @NotEmpty Set<DataLabel> labels) {

        public LabelRule {
            tool = tool == null || tool.isBlank() ? "*" : tool;
            labels = labels == null ? Set.of() : Set.copyOf(labels);
        }
    }
}
