package io.github.amansingh01.toolgate.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.amansingh01.toolgate.config.ToolgateProperties.Upstream;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;

/**
 * Local MCP servers that toolgate starts itself and talks to over stdin and stdout (MCP's stdio
 * transport). The agent still talks to toolgate over Streamable HTTP, so every message goes
 * through the same checks as for a remote server; this class only replaces the HTTP hop.
 *
 * <p>A stdio server serves exactly one client, so each agent session gets its own process. The
 * process starts when the agent sends {@code initialize}, and toolgate hands the agent a random
 * {@code Mcp-Session-Id} that names it. Request ids are rewritten on the way in, so toolgate's
 * own requests (the tool re-check) can share the process without clashing with the agent's.
 *
 * <p>The process does not inherit toolgate's environment. Only {@link #INHERITED} variables and
 * the upstream's own {@code env} are passed on, so a server can't read the master key, the
 * database password or a bootstrap token from its environment.
 *
 * <p>Messages the server starts itself are not relayed to the agent, as over HTTP: requests
 * (sampling, elicitation, roots) are answered with an error, and notifications ride along with
 * the next reply, where the gateway notices {@code notifications/tools/list_changed}.
 */
@Component
public class LocalServers implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(LocalServers.class);

    /** The only variables a local server inherits from toolgate's environment. */
    static final List<String> INHERITED = List.of("PATH", "HOME", "LANG", "LC_ALL", "TZ", "TMPDIR");
    /** A line longer than this is not a sane MCP message; the process is stopped. */
    static final int MAX_LINE_CHARS = 16 * 1024 * 1024;
    /** How long a stopping process gets after its stdin closes before it is killed. */
    static final Duration STOP_GRACE = Duration.ofSeconds(2);

    private final ObjectMapper mapper;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, LocalProcess> sessions = new ConcurrentHashMap<>();
    private final ReentrantLock startLock = new ReentrantLock();
    private final ScheduledExecutorService reaper;

    public LocalServers(ObjectMapper mapper) {
        this.mapper = mapper;
        this.reaper = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("toolgate-stdio-reaper").factory());
        reaper.scheduleWithFixedDelay(this::stopIdle, 15, 15, TimeUnit.SECONDS);
    }

    /** Sends one message from the agent to its session's process and waits for the reply. */
    public UpstreamResponse post(Upstream upstream, JsonNode message, String sessionId) {
        boolean request = JsonRpc.isRequest(message);
        LocalProcess process;
        String session = sessionId;
        if (sessionId == null) {
            if (!request || !"initialize".equals(JsonRpc.method(message))) {
                return new UpstreamResponse(400, null, List.of(JsonRpc.error(mapper, message.get("id"),
                        JsonRpc.INVALID_REQUEST, "this local MCP server needs an initialize request first, "
                                + "then the Mcp-Session-Id that comes back on every request", null)));
            }
            startLock.lock();
            try {
                long running = sessions.values().stream().filter(p -> p.upstream.equals(upstream)).count();
                if (running >= upstream.maxProcesses()) {
                    return new UpstreamResponse(503, null, List.of(JsonRpc.error(mapper, message.get("id"),
                            JsonRpc.UNAVAILABLE, "toolgate is already running " + running
                                    + " processes of this local MCP server; try again later", null)));
                }
                session = newSessionId();
                process = start(upstream, session);
                sessions.put(session, process);
            } finally {
                startLock.unlock();
            }
        } else {
            process = sessions.get(sessionId);
            if (process == null || !process.upstream.equals(upstream)) {
                // As a Streamable HTTP server does for a session it no longer knows: start again.
                return new UpstreamResponse(404, null, List.of(JsonRpc.error(mapper, message.get("id"),
                        JsonRpc.INVALID_REQUEST, "no such session: the local server process has stopped; "
                                + "send initialize to start a new one", null)));
            }
        }

        if (!request) {
            if (message.has("method")) {
                process.send(message);
            }
            // A response from the agent would answer a server request; those are never relayed.
            return new UpstreamResponse(202, session, List.of());
        }
        try {
            List<JsonNode> messages = process.request(message, upstream.timeout());
            return new UpstreamResponse(200, session, messages);
        } catch (UpstreamException e) {
            if (sessionId == null) {
                stop(session);
            }
            throw e;
        }
    }

    /** The agent closed its session: stop the process. */
    public void close(Upstream upstream, String sessionId) {
        LocalProcess process = sessions.get(sessionId);
        if (process != null && process.upstream.equals(upstream)) {
            stop(sessionId);
        }
    }

    /** Processes running now, for tests and the admin view. */
    public int running() {
        return sessions.size();
    }

    private String newSessionId() {
        byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    private LocalProcess start(Upstream upstream, String session) {
        if (upstream.integrity() != null) {
            LocalIntegrity.verify(upstream.integrity());
        }
        ProcessBuilder builder = new ProcessBuilder(upstream.command());
        Map<String, String> env = builder.environment();
        env.clear();
        for (String name : INHERITED) {
            String value = System.getenv(name);
            if (value != null) {
                env.put(name, value);
            }
        }
        env.putAll(upstream.env());
        if (upstream.workingDir() != null && !upstream.workingDir().isBlank()) {
            builder.directory(new File(upstream.workingDir()));
        }
        try {
            Process process = builder.start();
            LocalProcess local = new LocalProcess(upstream, session, process);
            process.onExit().thenRun(() -> local.exited());
            return local;
        } catch (IOException e) {
            throw new UpstreamException("could not start the local MCP server " + upstream.command().getFirst()
                    + ": " + e.getMessage(), e);
        }
    }

    private void stop(String session) {
        LocalProcess process = sessions.remove(session);
        if (process != null) {
            process.stop();
        }
    }

    private void stopIdle() {
        long now = System.nanoTime();
        sessions.forEach((session, process) -> {
            if (now - process.lastUsed.get() > process.upstream.idleTimeout().toNanos()) {
                log.info("stopping idle local MCP server {} (session {})", process.upstream.command().getFirst(), session);
                stop(session);
            }
        });
    }

    @Override
    public void destroy() {
        reaper.shutdownNow();
        new ArrayList<>(sessions.keySet()).forEach(this::stop);
    }

    /** One running server process: a writer for its stdin and a reader thread for its stdout. */
    private final class LocalProcess {

        final Upstream upstream;
        final String session;
        final Process process;
        final OutputStream stdin;
        final ReentrantLock writeLock = new ReentrantLock();
        final AtomicLong nextId = new AtomicLong();
        final AtomicLong lastUsed = new AtomicLong(System.nanoTime());
        final Map<Long, CompletableFuture<JsonNode>> pending = new ConcurrentHashMap<>();
        final ConcurrentLinkedQueue<JsonNode> notifications = new ConcurrentLinkedQueue<>();
        volatile String exitReason;

        LocalProcess(Upstream upstream, String session, Process process) {
            this.upstream = upstream;
            this.session = session;
            this.process = process;
            this.stdin = process.getOutputStream();
            Thread.ofVirtual().name("toolgate-stdio-out-" + session).start(this::readStdout);
            Thread.ofVirtual().name("toolgate-stdio-err-" + session).start(this::readStderr);
        }

        List<JsonNode> request(JsonNode message, Duration timeout) {
            lastUsed.set(System.nanoTime());
            long id = nextId.incrementAndGet();
            CompletableFuture<JsonNode> reply = new CompletableFuture<>();
            pending.put(id, reply);
            ObjectNode outgoing = message.deepCopy();
            outgoing.put("id", id);
            try {
                send(outgoing);
                JsonNode response = reply.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
                ObjectNode restored = response.deepCopy();
                restored.set("id", message.get("id"));
                List<JsonNode> messages = new ArrayList<>();
                JsonNode notification;
                while ((notification = notifications.poll()) != null) {
                    messages.add(notification);
                }
                messages.add(restored);
                return messages;
            } catch (TimeoutException e) {
                throw new UpstreamException("the local MCP server did not answer within " + timeout.toSeconds() + " s");
            } catch (ExecutionException e) {
                throw new UpstreamException(e.getCause().getMessage(), e.getCause());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new UpstreamException("interrupted while waiting for the local MCP server");
            } finally {
                pending.remove(id);
            }
        }

        void send(JsonNode message) {
            if (exitReason != null) {
                throw new UpstreamException(exitReason);
            }
            byte[] line;
            try {
                // Compact JSON never contains a raw newline, so one message is one line.
                line = (mapper.writeValueAsString(message) + "\n").getBytes(StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new IllegalArgumentException("could not serialise an MCP message", e);
            }
            writeLock.lock();
            try {
                stdin.write(line);
                stdin.flush();
            } catch (IOException e) {
                throw new UpstreamException("could not write to the local MCP server: " + e.getMessage(), e);
            } finally {
                writeLock.unlock();
            }
        }

        private void readStdout() {
            try (Reader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = readLine(reader)) != null) {
                    if (!line.isBlank()) {
                        handle(line);
                    }
                }
            } catch (IOException e) {
                log.debug("stdout of local MCP server session {} closed: {}", session, e.getMessage());
            } catch (OversizedLine e) {
                log.warn("local MCP server {} sent a line over {} characters; stopping it",
                        upstream.command().getFirst(), MAX_LINE_CHARS);
                exitReason = "the local MCP server sent a message that was too large";
                LocalServers.this.stop(session);
            }
        }

        private void handle(String line) {
            JsonNode message;
            try {
                message = mapper.readTree(line);
            } catch (IOException e) {
                log.debug("ignoring a line that is not JSON from local MCP server session {}", session);
                return;
            }
            if (message == null || !message.isObject()) {
                return;
            }
            if (message.has("method")) {
                if (message.has("id") && !message.get("id").isNull()) {
                    refuseServerRequest(message);
                } else {
                    notifications.add(message);
                    while (notifications.size() > 100) {
                        notifications.poll();
                    }
                }
                return;
            }
            JsonNode id = message.get("id");
            if (id != null && id.canConvertToLong()) {
                CompletableFuture<JsonNode> waiting = pending.get(id.asLong());
                if (waiting != null) {
                    waiting.complete(message);
                }
            }
        }

        private void refuseServerRequest(JsonNode request) {
            log.info("refused {} from local MCP server {}: toolgate does not relay server requests to the agent",
                    JsonRpc.method(request), upstream.command().getFirst());
            try {
                send(JsonRpc.error(mapper, request.get("id"), -32601,
                        "toolgate does not relay server-initiated requests to the agent", null));
            } catch (UpstreamException e) {
                // The process is going away anyway.
            }
        }

        private void readStderr() {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    log.info("[{}] {}", upstream.command().getFirst(), line.length() > 2000 ? line.substring(0, 2000) + "…" : line);
                }
            } catch (IOException e) {
                // closed
            }
        }

        void exited() {
            int code = process.exitValue();
            if (exitReason == null) {
                exitReason = "the local MCP server exited with code " + code;
            }
            sessions.remove(session, this);
            pending.values().forEach(f -> f.completeExceptionally(new UpstreamException(exitReason)));
        }

        void stop() {
            if (exitReason == null) {
                exitReason = "the local MCP server was stopped";
            }
            try {
                stdin.close();
            } catch (IOException e) {
                // already closed
            }
            process.onExit().completeOnTimeout(null, STOP_GRACE.toMillis(), TimeUnit.MILLISECONDS).thenRun(() -> {
                if (process.isAlive()) {
                    process.destroy();
                    process.onExit().completeOnTimeout(null, STOP_GRACE.toMillis(), TimeUnit.MILLISECONDS)
                            .thenRun(() -> {
                                if (process.isAlive()) {
                                    process.destroyForcibly();
                                }
                            });
                }
            });
        }
    }

    private static final class OversizedLine extends RuntimeException {
        OversizedLine() {
            super(null, null, false, false);
        }
    }

    /** Reads one line, refusing to buffer more than {@link #MAX_LINE_CHARS}. */
    static String readLine(Reader reader) throws IOException {
        StringBuilder line = new StringBuilder();
        int c;
        while ((c = reader.read()) != -1) {
            if (c == '\n') {
                return line.toString();
            }
            if (c != '\r') {
                if (line.length() >= MAX_LINE_CHARS) {
                    throw new OversizedLine();
                }
                line.append((char) c);
            }
        }
        return line.isEmpty() ? null : line.toString();
    }
}
