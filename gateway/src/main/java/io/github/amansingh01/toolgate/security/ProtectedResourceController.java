package io.github.amansingh01.toolgate.security;

import io.github.amansingh01.toolgate.agents.AgentOAuth;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

/**
 * OAuth 2.0 Protected Resource Metadata (RFC 9728) for toolgate's MCP endpoint. An MCP client that
 * gets a 401 from {@code /mcp} reads this to find the authorization server that issues tokens
 * for toolgate.
 */
@RestController
public class ProtectedResourceController {

    static final String PATH = "/.well-known/oauth-protected-resource";

    private final AgentOAuth oauth;

    public ProtectedResourceController(AgentOAuth oauth) {
        this.oauth = oauth;
    }

    @GetMapping({PATH, PATH + "/**"})
    public Map<String, Object> metadata(HttpServletRequest request) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("resource", oauth.enabled() ? oauth.config().resource() : base(request) + "/mcp");
        if (oauth.enabled()) {
            body.put("authorization_servers", List.of(oauth.config().issuer()));
        }
        body.put("bearer_methods_supported", List.of("header"));
        body.put("resource_name", "toolgate");
        return body;
    }

    static String metadataUrl(HttpServletRequest request) {
        return base(request) + PATH + "/mcp";
    }

    private static String base(HttpServletRequest request) {
        return ServletUriComponentsBuilder.fromContextPath(request).replacePath(request.getContextPath())
                .replaceQuery(null).build().toUriString();
    }
}
