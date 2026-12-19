package io.github.amansingh01.toolgate.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

/**
 * HashiCorp Vault in dev mode for tests, with the Transit engine on and a key for toolgate, and an
 * AppRole toolgate can sign in with that may only use that key.
 */
public final class VaultContainer {

    public static final String ROOT_TOKEN = "test-root-token";
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    private final GenericContainer<?> container = new GenericContainer<>("hashicorp/vault:1.18")
            .withEnv("VAULT_DEV_ROOT_TOKEN_ID", ROOT_TOKEN)
            .withEnv("VAULT_DEV_LISTEN_ADDRESS", "0.0.0.0:8200")
            .withExposedPorts(8200)
            .waitingFor(Wait.forHttp("/v1/sys/health").forPort(8200).forStatusCode(200));
    private String roleId;
    private String secretId;

    public VaultContainer start(String keyName) {
        container.start();
        call("POST", "sys/mounts/transit", "{\"type\":\"transit\"}");
        call("POST", "transit/keys/" + keyName, "{}");
        // An AppRole that can wrap, unwrap and rewrap with this one key, and read which version is newest.
        String policy = String.join("\n",
                "path \"transit/encrypt/" + keyName + "\" { capabilities = [\"update\"] }",
                "path \"transit/decrypt/" + keyName + "\" { capabilities = [\"update\"] }",
                "path \"transit/rewrap/" + keyName + "\" { capabilities = [\"update\"] }",
                "path \"transit/keys/" + keyName + "\" { capabilities = [\"read\"] }");
        call("PUT", "sys/policies/acl/toolgate", MAPPER.createObjectNode().put("policy", policy).toString());
        call("POST", "sys/auth/approle", "{\"type\":\"approle\"}");
        call("POST", "auth/approle/role/toolgate", "{\"token_policies\":[\"toolgate\"],\"token_ttl\":\"1h\"}");
        roleId = call("GET", "auth/approle/role/toolgate/role-id", null).path("data").path("role_id").asText();
        secretId = call("POST", "auth/approle/role/toolgate/secret-id", "{}").path("data").path("secret_id").asText();
        return this;
    }

    public String address() {
        return "http://" + container.getHost() + ":" + container.getMappedPort(8200);
    }

    public String roleId() {
        return roleId;
    }

    public String secretId() {
        return secretId;
    }

    /** Rotates the Transit key, as an operator would. Older versions still decrypt. */
    public void rotate(String keyName) {
        call("POST", "transit/keys/" + keyName + "/rotate", "{}");
    }

    public JsonNode call(String method, String path, String body) {
        try {
            HttpResponse<String> response = HTTP.send(HttpRequest.newBuilder(URI.create(address() + "/v1/" + path))
                    .header("X-Vault-Token", ROOT_TOKEN)
                    .header("Content-Type", "application/json")
                    .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body))
                    .build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 != 2) {
                throw new IllegalStateException("Vault " + method + " " + path + ": HTTP " + response.statusCode() + " " + response.body());
            }
            return response.body().isBlank() ? MAPPER.createObjectNode() : MAPPER.readTree(response.body());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public void stop() {
        container.stop();
    }
}
