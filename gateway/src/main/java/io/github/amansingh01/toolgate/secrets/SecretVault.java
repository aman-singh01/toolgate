package io.github.amansingh01.toolgate.secrets;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import io.github.amansingh01.toolgate.config.ToolgateProperties;
import io.github.amansingh01.toolgate.secrets.DecoyScanner.Encoding;
import io.github.amansingh01.toolgate.secrets.DecoyScanner.Hit;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

/**
 * Holds the real credentials and enforces the one rule about them: the agent only ever sees a
 * decoy, the decoy becomes the real key only on its way to the destination it belongs to, and the
 * decoy turning up anywhere else is a leak.
 *
 * <p>Lookups run on every tool call, so they read an immutable in-memory snapshot rather than the
 * database. The snapshot is rebuilt after every change and on a timer, so several toolgate
 * instances converge within {@code toolgate.secrets.refresh-interval}.
 */
@Service
public class SecretVault {

    private static final Logger log = LoggerFactory.getLogger(SecretVault.class);
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_.-]{1,100}");
    private static final Pattern TOOL = Pattern.compile("[A-Za-z0-9_./-]{1,255}");

    private final StoredSecretRepository repository;
    private final SecretCipher cipher;
    private final ToolgateProperties properties;
    private final Clock clock;
    private final DecoyGenerator generator = new DecoyGenerator();
    private final ScheduledExecutorService refresher = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "toolgate-secret-refresh");
        t.setDaemon(true);
        return t;
    });

    private volatile Snapshot snapshot = Snapshot.EMPTY;

    public SecretVault(StoredSecretRepository repository, SecretCipher cipher, ToolgateProperties properties,
                       Clock clock) {
        this.repository = repository;
        this.cipher = cipher;
        this.properties = properties;
        this.clock = clock;
    }

    /** One secret as the gateway uses it. {@code real} is null if it could not be decrypted. */
    record Entry(String name, String upstream, Set<String> tools, String decoy, SecretStatus status, String real) {

        boolean swappableAt(String targetUpstream, String tool) {
            return status == SecretStatus.ACTIVE && real != null && upstream.equals(targetUpstream)
                    && (tools.isEmpty() || tools.contains(tool));
        }
    }

    private record Snapshot(Map<String, Entry> byDecoy, List<Entry> withRealValue) {
        static final Snapshot EMPTY = new Snapshot(Map.of(), List.of());
    }

    @PostConstruct
    void start() {
        reload();
        long every = properties.secrets().refreshInterval().toMillis();
        refresher.scheduleWithFixedDelay(this::reloadQuietly, every, every, TimeUnit.MILLISECONDS);
    }

    @PreDestroy
    void stop() {
        refresher.shutdownNow();
    }

    public void reload() {
        Map<String, Entry> byDecoy = new LinkedHashMap<>();
        List<Entry> withReal = new ArrayList<>();
        for (StoredSecret secret : repository.findAll()) {
            String real = null;
            try {
                real = cipher.decrypt(secret.sealed(), secret.getName(), secret.getUpstream());
            } catch (IllegalStateException e) {
                // Still useful as a tripwire: its decoy is detected, it is just never swapped in.
                log.error("secret {} could not be decrypted; its decoy is still watched but it will not be swapped in",
                        secret.getName());
            }
            Entry entry = new Entry(secret.getName(), secret.getUpstream(), Set.copyOf(secret.getAllowedTools()),
                    secret.getDecoy(), secret.getStatus(), real);
            byDecoy.put(entry.decoy(), entry);
            if (real != null) {
                withReal.add(entry);
            }
        }
        // Longest values first, so a real key that contains another one is replaced whole.
        withReal.sort((a, b) -> Integer.compare(b.real().length(), a.real().length()));
        snapshot = new Snapshot(Map.copyOf(byDecoy), List.copyOf(withReal));
    }

    private void reloadQuietly() {
        try {
            reload();
        } catch (RuntimeException e) {
            log.warn("could not refresh the secret store: {}", e.getMessage());
        }
    }

    // ---- admin operations ------------------------------------------------------------------

    public StoredSecret store(String name, String value, String upstream, List<String> tools, String admin) {
        if (name == null || !NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("name must be 1-100 letters, digits, '.', '_' or '-'");
        }
        if (upstream == null || !properties.upstreams().containsKey(upstream)) {
            throw new IllegalArgumentException("upstream must be one of " + properties.upstreams().keySet());
        }
        List<String> allowed = tools == null ? List.of() : List.copyOf(new LinkedHashSet<>(tools));
        for (String tool : allowed) {
            if (tool == null || !TOOL.matcher(tool).matches()) {
                throw new IllegalArgumentException("tools must be plain tool names");
            }
        }
        if (repository.existsByName(name)) {
            throw new SecretConflictException("a secret named " + name + " already exists; revoke it or pick another name");
        }
        if (value != null && snapshot.byDecoy().containsKey(value)) {
            throw new IllegalArgumentException("that value is one of toolgate's decoys, not a real secret");
        }
        String decoy = generator.decoyFor(value, candidate ->
                snapshot.byDecoy().containsKey(candidate) || repository.existsByDecoy(candidate));
        StoredSecret secret = new StoredSecret(name, upstream, allowed, decoy,
                cipher.encrypt(value, name, upstream), clock.instant(), admin);
        try {
            secret = repository.saveAndFlush(secret);
        } catch (DataIntegrityViolationException e) {
            throw new SecretConflictException("a secret named " + name + " already exists");
        }
        reload();
        return secret;
    }

    public StoredSecret revoke(String name, String admin) {
        StoredSecret secret = repository.findByName(name)
                .orElseThrow(() -> new NoSuchElementException("No secret named " + name));
        if (secret.getStatus() != SecretStatus.REVOKED) {
            secret.revoke(clock.instant(), admin);
            secret = repository.saveAndFlush(secret);
        }
        reload();
        return secret;
    }

    public List<StoredSecret> list() {
        return repository.findAllByOrderByName();
    }

    /** What a key rotation did. {@code failed} names secrets that could not be moved; they are left as they were. */
    public record Rotation(String provider, String currentKey, int rewrapped, int upgraded, int alreadyCurrent,
                           List<String> failed) {
    }

    /**
     * Moves every secret to the key provider's newest key: data keys are re-wrapped (with Vault,
     * by Transit's rewrap, so toolgate never sees the new key), and rows from before v0.4 get a data
     * key of their own. Values and decoys stay the same, and calls keep working throughout: a
     * secret is readable under its old key until its row is updated, and under the new one after.
     */
    public Rotation rotate() {
        cipher.provider().refresh();
        int rewrapped = 0;
        int upgraded = 0;
        int current = 0;
        List<String> failed = new ArrayList<>();
        for (StoredSecret secret : repository.findAllByOrderByName()) {
            SecretCipher.Sealed before = secret.sealed();
            SecretCipher.Sealed after;
            try {
                after = cipher.rotate(before, secret.getName(), secret.getUpstream());
            } catch (IllegalStateException e) {
                log.error("secret {} could not be moved to the new key: {}", secret.getName(), e.getMessage());
                failed.add(secret.getName());
                continue;
            }
            if (after == null) {
                current++;
                continue;
            }
            secret.reseal(after);
            try {
                repository.saveAndFlush(secret);
            } catch (org.springframework.orm.ObjectOptimisticLockingFailureException e) {
                // Changed by someone else meanwhile (revoked, or rotated on another instance): leave it.
                failed.add(secret.getName());
                continue;
            }
            if (before.version() == SecretCipher.LEGACY) {
                upgraded++;
            } else {
                rewrapped++;
            }
        }
        reload();
        return new Rotation(cipher.provider().name(), cipher.provider().currentKeyRef(), rewrapped, upgraded, current,
                List.copyOf(failed));
    }

    /** How many secrets each key protects, and whether any still need moving to the newest. */
    public record KeyStatus(String provider, String currentKey, Map<String, Integer> secretsByKey, int needRotation) {
    }

    public KeyStatus keyStatus() {
        cipher.provider().refresh();
        Map<String, Integer> byKey = new java.util.TreeMap<>();
        int stale = 0;
        for (StoredSecret secret : repository.findAll()) {
            SecretCipher.Sealed sealed = secret.sealed();
            byKey.merge(cipher.describe(sealed), 1, Integer::sum);
            try {
                if (!cipher.isCurrent(sealed)) {
                    stale++;
                }
            } catch (IllegalStateException e) {
                stale++;
            }
        }
        return new KeyStatus(cipher.provider().name(), cipher.provider().currentKeyRef(), byKey, stale);
    }

    // ---- the request path ------------------------------------------------------------------

    /** A decoy found where it does not belong. */
    public record Leak(String secret, String path, Encoding encoding, String why) {

        public String describe() {
            return "decoy for secret '" + secret + "' found " + encoding.description() + " in " + path + ": " + why;
        }
    }

    /**
     * The verdict on one outbound message. If {@code leaks} is empty, {@code params} is what to
     * send upstream (decoys already swapped for real keys) and {@code swapped} names the secrets
     * that were swapped in.
     */
    public record Outbound(List<Leak> leaks, Set<String> swapped, JsonNode params) {

        public boolean blocked() {
            return !leaks.isEmpty();
        }
    }

    /**
     * Checks the params of a message the agent is sending to {@code upstream}. Only plain decoys
     * inside {@code params.arguments} of a {@code tools/call} to the secret's own upstream (and
     * tool, if it is restricted) are swapped. Everything else that carries a decoy is a leak.
     */
    public Outbound inspectOutbound(String upstream, String method, String toolName, JsonNode params) {
        return inspectOutbound(upstream, method, toolName, params, "params");
    }

    /** Same check for a whole message that is not a request (a notification or a response). */
    public Outbound inspectMessage(String upstream, String kind, JsonNode message) {
        return inspectOutbound(upstream, kind, null, message, "message");
    }

    private Outbound inspectOutbound(String upstream, String method, String toolName, JsonNode params, String root) {
        Snapshot current = snapshot;
        if (params == null || params.isMissingNode() || params.isNull() || current.byDecoy().isEmpty()) {
            return new Outbound(List.of(), Set.of(), params);
        }
        List<Leak> leaks = new ArrayList<>();
        Set<String> swapped = new LinkedHashSet<>();
        JsonNode rewritten = walkOutbound(params.deepCopy(), root, upstream, method, toolName, current, leaks, swapped);
        return leaks.isEmpty() ? new Outbound(List.of(), Set.copyOf(swapped), rewritten)
                : new Outbound(List.copyOf(leaks), Set.of(), params);
    }

    private JsonNode walkOutbound(JsonNode node, String path, String upstream, String method, String toolName,
                                  Snapshot current, List<Leak> leaks, Set<String> swapped) {
        if (node.isTextual()) {
            String text = node.asText();
            List<Hit> hits = DecoyScanner.scan(text, current.byDecoy().keySet());
            if (hits.isEmpty()) {
                return node;
            }
            boolean inArguments = "tools/call".equals(method) && path.startsWith("params.arguments");
            String replaced = text;
            for (Hit hit : hits) {
                Entry entry = current.byDecoy().get(hit.decoy());
                String why = whyNotSwappable(entry, hit, inArguments, upstream, toolName);
                if (why != null) {
                    leaks.add(new Leak(entry.name(), path, hit.encoding(), why));
                } else {
                    replaced = replaced.replace(entry.decoy(), entry.real());
                    swapped.add(entry.name());
                }
            }
            return TextNode.valueOf(replaced);
        }
        if (node.isObject()) {
            ObjectNode object = (ObjectNode) node;
            List<String> names = new ArrayList<>();
            object.fieldNames().forEachRemaining(names::add);
            for (String field : names) {
                for (Hit hit : DecoyScanner.scan(field, current.byDecoy().keySet())) {
                    leaks.add(new Leak(current.byDecoy().get(hit.decoy()).name(), path + " (a field name)",
                            hit.encoding(), "a credential can only travel as a value"));
                }
                object.set(field, walkOutbound(object.get(field), path + "." + field, upstream, method, toolName,
                        current, leaks, swapped));
            }
            return object;
        }
        if (node.isArray()) {
            ArrayNode array = (ArrayNode) node;
            for (int i = 0; i < array.size(); i++) {
                array.set(i, walkOutbound(array.get(i), path + "[" + i + "]", upstream, method, toolName,
                        current, leaks, swapped));
            }
            return array;
        }
        return node;
    }

    private static String whyNotSwappable(Entry entry, Hit hit, boolean inArguments, String upstream, String toolName) {
        if (entry.status() == SecretStatus.REVOKED) {
            return "this secret was revoked, so any use of its decoy is a leak";
        }
        if (!entry.upstream().equals(upstream)) {
            return "it belongs to upstream '" + entry.upstream() + "', not '" + upstream + "'";
        }
        if (!inArguments) {
            return "only the arguments of a tool call can carry a credential";
        }
        if (!entry.tools().isEmpty() && !entry.tools().contains(toolName)) {
            return "on '" + entry.upstream() + "' it may only be sent to " + String.join(", ", entry.tools());
        }
        if (hit.encoding() != Encoding.PLAIN) {
            return "it was disguised, which only happens when something is trying to sneak it out";
        }
        if (entry.real() == null) {
            return "the real value could not be decrypted, so the decoy cannot be swapped";
        }
        return null;
    }

    /** A reply with every real secret value replaced by its decoy. */
    public record Scrubbed(JsonNode body, Set<String> redacted) {
    }

    /**
     * Replaces real secret values in a reply before it reaches the agent. A server that echoes
     * its own key back (in a config dump, an error message, a debug field) would otherwise hand
     * the model the very thing it must never hold.
     */
    public Scrubbed scrubInbound(JsonNode body) {
        Snapshot current = snapshot;
        if (body == null || current.withRealValue().isEmpty()) {
            return new Scrubbed(body, Set.of());
        }
        Set<String> redacted = new LinkedHashSet<>();
        JsonNode result = scrub(body, current, redacted, false);
        return new Scrubbed(redacted.isEmpty() ? body : result, Set.copyOf(redacted));
    }

    private JsonNode scrub(JsonNode node, Snapshot current, Set<String> redacted, boolean copied) {
        if (node.isTextual()) {
            String text = node.asText();
            String out = text;
            for (Entry entry : current.withRealValue()) {
                if (out.contains(entry.real())) {
                    out = out.replace(entry.real(), entry.decoy());
                    redacted.add(entry.name());
                }
            }
            return out.equals(text) ? node : TextNode.valueOf(out);
        }
        if (node.isContainerNode()) {
            JsonNode copy = copied ? node : node.deepCopy();
            if (copy.isObject()) {
                ObjectNode object = (ObjectNode) copy;
                Iterator<Map.Entry<String, JsonNode>> fields = object.fields();
                List<Map.Entry<String, JsonNode>> all = new ArrayList<>();
                fields.forEachRemaining(all::add);
                for (Map.Entry<String, JsonNode> field : all) {
                    object.set(field.getKey(), scrub(field.getValue(), current, redacted, true));
                }
            } else {
                ArrayNode array = (ArrayNode) copy;
                for (int i = 0; i < array.size(); i++) {
                    array.set(i, scrub(array.get(i), current, redacted, true));
                }
            }
            return copy;
        }
        return node;
    }
}
