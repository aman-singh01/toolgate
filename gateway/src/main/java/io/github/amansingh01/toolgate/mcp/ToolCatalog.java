package io.github.amansingh01.toolgate.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.amansingh01.toolgate.config.ToolgateProperties;
import io.github.amansingh01.toolgate.config.ToolgateProperties.Upstream;
import io.github.amansingh01.toolgate.pinning.ToolFingerprint;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * What each upstream says its tools are right now, so a call can be checked against the server's
 * current definition and not only against what the agent last listed.
 *
 * <p>Fetching {@code tools/list} before every call would double the traffic to the upstream, so
 * each upstream's list is kept for {@code toolgate.pinning.recheck-max-age} (2 seconds by
 * default). Only one fetch per upstream runs at a time: when many calls find the list stale at
 * once, they all wait for the same fetch. A {@code tools/list} reply the agent asked for refreshes
 * the list too, and a {@code notifications/tools/list_changed} from the server throws it away.
 *
 * <p>The fetch is an ordinary {@code tools/list} with a random numeric id, sent with the calling
 * agent's MCP session, so the server can't tell toolgate's check apart from an agent listing tools
 * and show the check a different answer.
 */
@Component
public class ToolCatalog {

    /** Most pages followed when an upstream paginates its tool list. */
    static final int MAX_PAGES = 50;

    /** One tool as the server describes it now, with the hash toolgate pins. */
    public record CurrentTool(JsonNode definition, String hash) {
    }

    /** The answer to "what is this tool now?". */
    public sealed interface Lookup permits Found, Missing, Unavailable {
    }

    public record Found(CurrentTool tool) implements Lookup {
    }

    /** The server's current list doesn't have the tool. */
    public record Missing() implements Lookup {
    }

    /**
     * The list couldn't be fetched. {@code httpStatus} is the upstream's HTTP status when it
     * answered with an error (a 404 means the agent's MCP session expired), or 0 if it couldn't
     * be reached at all.
     */
    public record Unavailable(int httpStatus, String reason, JsonNode upstreamBody) implements Lookup {
    }

    private record Snapshot(Map<String, CurrentTool> tools, long fetchedAtNanos) {
    }

    /** Thrown inside a fetch; carries what the caller needs to answer the agent. */
    private static final class FetchFailed extends RuntimeException {
        final transient Unavailable unavailable;

        FetchFailed(Unavailable unavailable) {
            super(unavailable.reason(), null, false, false);
            this.unavailable = unavailable;
        }
    }

    private static final class Slot {
        final ReentrantLock lock = new ReentrantLock();
        volatile Snapshot snapshot;
        CompletableFuture<Snapshot> inflight;
    }

    private final UpstreamClient upstreamClient;
    private final ToolFingerprint fingerprint;
    private final ObjectMapper mapper;
    private final long maxAgeNanos;
    private final LongSupplier nanoTime;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Slot> slots = new ConcurrentHashMap<>();

    @Autowired
    public ToolCatalog(UpstreamClient upstreamClient, ToolFingerprint fingerprint, ObjectMapper mapper,
                       ToolgateProperties properties) {
        this(upstreamClient, fingerprint, mapper, properties.pinning().recheckMaxAge(), System::nanoTime);
    }

    ToolCatalog(UpstreamClient upstreamClient, ToolFingerprint fingerprint, ObjectMapper mapper,
                Duration maxAge, LongSupplier nanoTime) {
        this.upstreamClient = upstreamClient;
        this.fingerprint = fingerprint;
        this.mapper = mapper;
        this.maxAgeNanos = maxAge.toNanos();
        this.nanoTime = nanoTime;
    }

    /**
     * The tool as the upstream describes it now: from the kept list if it is fresh enough,
     * otherwise from a new {@code tools/list}, fetched with the calling agent's MCP session.
     */
    public Lookup lookup(String upstreamName, Upstream upstream, String toolName,
                         String sessionId, String protocolVersion) {
        Snapshot snapshot;
        try {
            snapshot = current(upstreamName, upstream, sessionId, protocolVersion);
        } catch (FetchFailed e) {
            return e.unavailable;
        }
        CurrentTool tool = snapshot.tools().get(toolName);
        return tool == null ? new Missing() : new Found(tool);
    }

    /** Replaces the kept list with a complete {@code tools/list} reply the agent asked for. */
    public void replace(String upstreamName, JsonNode tools) {
        if (tools != null && tools.isArray()) {
            Map<String, CurrentTool> byName = new HashMap<>();
            add(byName, tools);
            slot(upstreamName).snapshot = new Snapshot(Map.copyOf(byName), nanoTime.getAsLong());
        }
    }

    /** Forgets the kept list, so the next call fetches a new one. */
    public void invalidate(String upstreamName) {
        Slot slot = slots.get(upstreamName);
        if (slot != null) {
            slot.snapshot = null;
        }
    }

    private Slot slot(String upstreamName) {
        return slots.computeIfAbsent(upstreamName, name -> new Slot());
    }

    private boolean fresh(Snapshot snapshot) {
        return snapshot != null && nanoTime.getAsLong() - snapshot.fetchedAtNanos() < maxAgeNanos;
    }

    private Snapshot current(String upstreamName, Upstream upstream, String sessionId, String protocolVersion) {
        Slot slot = slot(upstreamName);
        Snapshot snapshot = slot.snapshot;
        if (fresh(snapshot)) {
            return snapshot;
        }
        CompletableFuture<Snapshot> pending;
        boolean mine = false;
        slot.lock.lock();
        try {
            snapshot = slot.snapshot;
            if (fresh(snapshot)) {
                return snapshot;
            }
            if (slot.inflight == null) {
                slot.inflight = new CompletableFuture<>();
                mine = true;
            }
            pending = slot.inflight;
        } finally {
            slot.lock.unlock();
        }

        if (mine) {
            try {
                Snapshot fetched = fetch(upstream, sessionId, protocolVersion);
                slot.snapshot = fetched;
                pending.complete(fetched);
            } catch (RuntimeException e) {
                pending.completeExceptionally(e);
            } finally {
                slot.lock.lock();
                try {
                    slot.inflight = null;
                } finally {
                    slot.lock.unlock();
                }
            }
        }
        try {
            return pending.get(upstream.timeout().toMillis() + 1000, TimeUnit.MILLISECONDS);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof FetchFailed failed) {
                throw failed;
            }
            throw new FetchFailed(new Unavailable(0, "could not list the upstream's tools: " + e.getCause().getMessage(), null));
        } catch (TimeoutException e) {
            throw new FetchFailed(new Unavailable(0, "timed out listing the upstream's tools", null));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new FetchFailed(new Unavailable(0, "interrupted while listing the upstream's tools", null));
        }
    }

    private Snapshot fetch(Upstream upstream, String sessionId, String protocolVersion) {
        long started = nanoTime.getAsLong();
        Map<String, CurrentTool> byName = new HashMap<>();
        String cursor = null;
        for (int page = 0; page < MAX_PAGES; page++) {
            ObjectNode request = mapper.createObjectNode();
            request.put("jsonrpc", "2.0");
            // Positive and below 2^53, so it reads like any client's id.
            request.put("id", 1 + (random.nextLong() >>> 12));
            request.put("method", "tools/list");
            ObjectNode params = request.putObject("params");
            if (cursor != null) {
                params.put("cursor", cursor);
            }
            UpstreamResponse response;
            try {
                response = upstreamClient.post(upstream, request, sessionId, protocolVersion);
            } catch (UpstreamException e) {
                throw new FetchFailed(new Unavailable(0, "could not reach the upstream to re-check the tool: "
                        + e.getMessage(), null));
            }
            Optional<JsonNode> reply = response.responseTo(request);
            if (response.status() >= 400 || reply.isEmpty() || !reply.get().path("result").path("tools").isArray()) {
                throw new FetchFailed(new Unavailable(response.status() >= 400 ? response.status() : 0,
                        "could not re-check the tool: the upstream answered tools/list with HTTP " + response.status()
                                + (reply.isPresent() && reply.get().has("error") ? " and an error" : ""),
                        response.messages().isEmpty() ? null : response.messages().getFirst()));
            }
            JsonNode result = reply.get().path("result");
            add(byName, result.path("tools"));
            cursor = result.path("nextCursor").asText(null);
            if (cursor == null || cursor.isEmpty()) {
                return new Snapshot(Map.copyOf(byName), started);
            }
        }
        throw new FetchFailed(new Unavailable(0, "could not re-check the tool: the upstream's tool list ran past "
                + MAX_PAGES + " pages", null));
    }

    private void add(Map<String, CurrentTool> byName, JsonNode tools) {
        for (JsonNode tool : tools) {
            String name = tool.path("name").asText(null);
            if (name != null) {
                byName.put(name, new CurrentTool(tool, fingerprint.hash(tool)));
            }
        }
    }
}
