package io.github.amansingh01.toolgate.secrets;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.amansingh01.toolgate.config.ToolgateProperties;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Wraps data keys with a key in HashiCorp Vault's Transit engine, so the key that protects every
 * stored secret never leaves Vault and toolgate holds no master key at all. Vault rotates the key
 * ({@code vault write -f transit/keys/toolgate/rotate}) while older versions still decrypt; toolgate
 * then re-wraps each data key with the newest version ({@code POST /admin/secrets/rotate}) through
 * Transit's rewrap, without ever seeing a secret's value.
 *
 * <p>Signs in to Vault with a token, or with AppRole (role id and secret id), logging in again when
 * the token runs out or is refused. Works the same with OpenBao, Vault's open-source fork.
 */
public class VaultKeyProvider implements KeyProvider {

    private static final Pattern VERSION = Pattern.compile("^vault:v(\\d+):");
    private static final long LATEST_CACHE_NANOS = Duration.ofSeconds(10).toNanos();

    private final ToolgateProperties.Vault config;
    private final ObjectMapper mapper;
    private final HttpClient http;
    private volatile String token;
    private volatile long tokenExpiresAtNanos = Long.MAX_VALUE;
    private volatile int latestVersion;
    private volatile long latestReadAt;

    public VaultKeyProvider(ToolgateProperties properties, ObjectMapper mapper) {
        this.config = properties.secrets().vault();
        this.mapper = mapper;
        if (config.address() == null) {
            throw new IllegalStateException("toolgate.secrets.vault.address is not set; it is needed with provider VAULT");
        }
        if (config.token() == null && (config.roleId() == null || config.secretId() == null)) {
            throw new IllegalStateException("toolgate.secrets.vault needs a token, or an AppRole role-id and secret-id");
        }
        this.http = HttpClient.newBuilder().connectTimeout(config.timeout()).build();
        this.token = config.token();
        // Fail at startup, not on the first secret, if Vault or the key is not there.
        latestVersion();
    }

    @Override
    public String name() {
        return "vault";
    }

    @Override
    public String currentKeyRef() {
        return "vault:" + config.keyName();
    }

    @Override
    public String wrap(byte[] dataKey, String context) {
        ObjectNode body = mapper.createObjectNode().put("plaintext", Base64.getEncoder().encodeToString(dataKey));
        return call("POST", config.transitPath() + "/encrypt/" + config.keyName(), body)
                .path("data").path("ciphertext").asText();
    }

    @Override
    public byte[] unwrap(String wrapped, String keyRef, String context) {
        checkRef(keyRef);
        ObjectNode body = mapper.createObjectNode().put("ciphertext", wrapped);
        String plaintext = call("POST", config.transitPath() + "/decrypt/" + config.keyName(), body)
                .path("data").path("plaintext").asText("");
        return Base64.getDecoder().decode(plaintext);
    }

    @Override
    public boolean isCurrent(String wrapped, String keyRef) {
        return currentKeyRef().equals(keyRef) && version(wrapped) >= latestVersion();
    }

    @Override
    public String rewrap(String wrapped, String keyRef, String context) {
        checkRef(keyRef);
        ObjectNode body = mapper.createObjectNode().put("ciphertext", wrapped);
        return call("POST", config.transitPath() + "/rewrap/" + config.keyName(), body)
                .path("data").path("ciphertext").asText();
    }

    @Override
    public String describe(String wrapped, String keyRef) {
        return keyRef + " v" + version(wrapped);
    }

    @Override
    public void refresh() {
        latestReadAt = System.nanoTime() - LATEST_CACHE_NANOS - 1;
    }

    /** The newest version of the Transit key, read at most every ten seconds. */
    public int latestVersion() {
        long now = System.nanoTime();
        if (latestVersion == 0 || now - latestReadAt > LATEST_CACHE_NANOS) {
            JsonNode key = call("GET", config.transitPath() + "/keys/" + config.keyName(), null);
            latestVersion = key.path("data").path("latest_version").asInt();
            latestReadAt = now;
        }
        return latestVersion;
    }

    static int version(String wrapped) {
        Matcher m = VERSION.matcher(wrapped == null ? "" : wrapped);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    private void checkRef(String keyRef) {
        if (!currentKeyRef().equals(keyRef)) {
            throw new IllegalStateException("this secret's data key was wrapped by '" + keyRef + "', not by the Vault key "
                    + config.keyName());
        }
    }

    private JsonNode call(String method, String path, JsonNode body) {
        for (int attempt = 1; ; attempt++) {
            HttpResponse<String> response = send(method, path, body);
            if ((response.statusCode() == 403 || response.statusCode() == 401) && config.roleId() != null && attempt == 1) {
                token = null; // expired or revoked: log in again once
                continue;
            }
            if (response.statusCode() / 100 != 2) {
                throw new IllegalStateException("Vault answered HTTP " + response.statusCode() + " to " + method + " "
                        + path + errors(response.body()));
            }
            try {
                return mapper.readTree(response.body());
            } catch (IOException e) {
                throw new IllegalStateException("Vault sent a reply toolgate could not read", e);
            }
        }
    }

    private HttpResponse<String> send(String method, String path, JsonNode body) {
        try {
            HttpRequest.Builder request = HttpRequest.newBuilder(url(path))
                    .timeout(config.timeout())
                    .header("X-Vault-Token", token())
                    .header("Content-Type", "application/json")
                    .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                            : HttpRequest.BodyPublishers.ofString(body.toString()));
            if (config.namespace() != null) {
                request.header("X-Vault-Namespace", config.namespace());
            }
            return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new IllegalStateException("toolgate could not reach Vault at " + config.address() + ": " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while talking to Vault", e);
        }
    }

    private String token() {
        String t = token;
        if (t != null && (config.roleId() == null || System.nanoTime() - tokenExpiresAtNanos < 0)) {
            return t;
        }
        synchronized (this) {
            if (token != null && System.nanoTime() - tokenExpiresAtNanos < 0) {
                return token;
            }
            ObjectNode login = mapper.createObjectNode().put("role_id", config.roleId()).put("secret_id", config.secretId());
            try {
                HttpRequest.Builder request = HttpRequest.newBuilder(url("auth/" + config.approlePath() + "/login"))
                        .timeout(config.timeout()).header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(login.toString()));
                if (config.namespace() != null) {
                    request.header("X-Vault-Namespace", config.namespace());
                }
                HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() != 200) {
                    throw new IllegalStateException("Vault refused toolgate's AppRole login: HTTP " + response.statusCode()
                            + errors(response.body()));
                }
                JsonNode auth = mapper.readTree(response.body()).path("auth");
                token = auth.path("client_token").asText();
                long lease = Math.max(30, auth.path("lease_duration").asLong(3600));
                // Log in again a little before the token runs out.
                tokenExpiresAtNanos = System.nanoTime() + Duration.ofSeconds(lease * 9 / 10).toNanos();
                return token;
            } catch (IOException e) {
                throw new IllegalStateException("toolgate could not reach Vault at " + config.address() + ": " + e.getMessage(), e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while logging in to Vault", e);
            }
        }
    }

    private URI url(String path) {
        String base = config.address().toString().replaceAll("/+$", "");
        return URI.create(base + "/v1/" + path);
    }

    private String errors(String body) {
        try {
            JsonNode errors = mapper.readTree(body).path("errors");
            return errors.isArray() && !errors.isEmpty() ? ": " + errors : "";
        } catch (IOException | RuntimeException e) {
            return "";
        }
    }

    @Override
    public String toString() {
        return "VaultKeyProvider[" + config.address() + ", key " + config.keyName() + "]";
    }
}
