package io.github.amansingh01.toolgate.provenance;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.amansingh01.toolgate.config.ToolgateProperties;
import io.lettuce.core.ClientOptions;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisException;
import io.lettuce.core.RedisNoScriptException;
import io.lettuce.core.RedisURI;
import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.TimeoutOptions;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.sync.RedisCommands;
import jakarta.annotation.PreDestroy;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Function;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Sessions kept in Redis, so several toolgate instances behind a load balancer see the same
 * session: an agent whose first call (reading private data) lands on one instance and whose second
 * call (sending data out) lands on another is still held.
 *
 * <p>How a call is kept atomic across instances:
 * <ol>
 *   <li>One Lua script takes the session's lock ({@code SET NX PX} with a random token) and, in
 *       the same round trip, reads the session. If the lock is taken, the caller backs off and
 *       tries again until {@code toolgate.sessions.lock-wait} runs out.</li>
 *   <li>The decision is made in this process.</li>
 *   <li>A second script checks the token is still ours, writes the changes and releases the lock,
 *       all at once. If the lease ran out meanwhile, nothing is written and the call is refused,
 *       because another instance may have used the session in between.</li>
 * </ol>
 *
 * Every failure to reach Redis refuses the call rather than letting it through unchecked.
 * Each session's keys expire after the policy's idle timeout. Only fingerprints are stored, never
 * the text of a result.
 *
 * <p>Works with a single Redis or one behind Sentinel ({@code redis-sentinel://} URLs). Redis
 * Cluster is not supported, because the commit script also updates the session index.
 */
@Component
@ConditionalOnProperty(prefix = "toolgate.sessions", name = "store", havingValue = "REDIS")
public class RedisSessionStore implements SessionStore, HealthIndicator {

    private static final String ACQUIRE = """
            if not redis.call('SET', KEYS[1], ARGV[1], 'NX', 'PX', ARGV[2]) then
              return {0, redis.call('PTTL', KEYS[1])}
            end
            redis.call('HSETNX', KEYS[2], 'id', ARGV[5])
            redis.call('HSETNX', KEYS[2], 'startedAt', ARGV[4])
            redis.call('HSET', KEYS[2], 'lastSeen', ARGV[4])
            redis.call('PEXPIRE', KEYS[2], ARGV[6])
            local sources = {}
            if ARGV[3] == '1' then sources = redis.call('LRANGE', KEYS[4], 0, -1) end
            return {1, redis.call('HGETALL', KEYS[2]), redis.call('LRANGE', KEYS[3], 0, -1), sources}
            """;

    private static final String COMMIT = """
            if redis.call('GET', KEYS[1]) ~= ARGV[1] then return 0 end
            redis.call('HSET', KEYS[2], 'calls', ARGV[4], 'lastSeen', ARGV[2])
            for i = 7, #ARGV, 2 do
              local label = ARGV[i]
              redis.call('HINCRBY', KEYS[2], 'total:' .. label, 1)
              if redis.call('HINCRBY', KEYS[2], 'kept:' .. label, 1) <= tonumber(ARGV[5]) then
                redis.call('RPUSH', KEYS[3], ARGV[i + 1])
              else
                redis.call('HINCRBY', KEYS[2], 'kept:' .. label, -1)
              end
            end
            redis.call('PEXPIRE', KEYS[2], ARGV[3])
            redis.call('PEXPIRE', KEYS[3], ARGV[3])
            redis.call('PEXPIRE', KEYS[4], ARGV[3])
            redis.call('ZADD', KEYS[5], ARGV[2], ARGV[6])
            redis.call('DEL', KEYS[1])
            return 1
            """;

    private static final String RELEASE = """
            if redis.call('GET', KEYS[1]) == ARGV[1] then return redis.call('DEL', KEYS[1]) end
            return 0
            """;

    private static final String ADD_SOURCES = """
            redis.call('HSETNX', KEYS[1], 'id', ARGV[5])
            redis.call('HSETNX', KEYS[1], 'startedAt', ARGV[1])
            redis.call('HSET', KEYS[1], 'lastSeen', ARGV[1])
            for i = 6, #ARGV do redis.call('RPUSH', KEYS[2], ARGV[i]) end
            redis.call('LTRIM', KEYS[2], -tonumber(ARGV[3]), -1)
            redis.call('PEXPIRE', KEYS[1], ARGV[2])
            redis.call('PEXPIRE', KEYS[2], ARGV[2])
            redis.call('ZADD', KEYS[3], ARGV[1], ARGV[4])
            return 1
            """;

    private static final String VIEW = """
            if redis.call('EXISTS', KEYS[1]) == 0 then return {0} end
            return {1, redis.call('HGETALL', KEYS[1]), redis.call('LRANGE', KEYS[2], 0, -1), redis.call('LLEN', KEYS[3])}
            """;

    /** Most sessions the admin list shows. */
    static final int MAX_LISTED = 500;

    private final RedisClient client;
    private final StatefulRedisConnection<String, String> connection;
    private final RedisCommands<String, String> redis;
    private final Map<String, String> shas = new HashMap<>();
    private final ObjectMapper mapper;
    private final Clock clock;
    private final String prefix;
    private final String indexKey;
    private final Duration idleTimeout;
    private final Duration lease;
    private final Duration wait;
    private final SecureRandom random = new SecureRandom();

    public RedisSessionStore(ToolgateProperties properties, ObjectMapper mapper, Clock clock) {
        ToolgateProperties.Sessions config = properties.sessions();
        this.mapper = mapper;
        this.clock = clock;
        this.prefix = config.redisKeyPrefix();
        this.indexKey = prefix + "sessions";
        this.idleTimeout = properties.policy().sessionIdleTimeout();
        this.lease = config.lockLease();
        this.wait = config.lockWait();
        this.client = RedisClient.create(RedisURI.create(config.redisUrl().toString()));
        client.setOptions(ClientOptions.builder()
                // Fail at once while disconnected instead of queueing calls behind a dead link.
                .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
                .timeoutOptions(TimeoutOptions.enabled(Duration.ofSeconds(2)))
                .build());
        this.connection = connect(client, config.redisUrl());
        this.redis = connection.sync();
        for (String script : List.of(ACQUIRE, COMMIT, RELEASE, ADD_SOURCES, VIEW, COUNT)) {
            shas.put(script, redis.scriptLoad(script));
        }
    }

    /** Redis may still be starting (in Compose, say), so keep trying for half a minute. */
    private static StatefulRedisConnection<String, String> connect(RedisClient client, java.net.URI url) {
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (true) {
            try {
                return client.connect();
            } catch (RedisException e) {
                if (System.nanoTime() > deadline) {
                    client.shutdown();
                    throw new IllegalStateException("toolgate.sessions.store is REDIS but Redis at "
                            + url.getHost() + ":" + url.getPort() + " can't be reached", e);
                }
                try {
                    Thread.sleep(1_000);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    client.shutdown();
                    throw new IllegalStateException("interrupted while connecting to Redis", interrupted);
                }
            }
        }
    }

    @Override
    public <T> T locked(String sessionId, boolean withSources, Function<LockedSession, T> work) {
        Keys keys = keys(sessionId);
        String token = Long.toUnsignedString(random.nextLong(), 36);
        long deadline = System.nanoTime() + wait.toNanos();
        long pause = 2;
        List<Object> got;
        try {
            while (true) {
                got = run(ACQUIRE, keys.forAcquire(), token, Long.toString(lease.toMillis()),
                        withSources ? "1" : "0", Long.toString(clock.millis()), sessionId,
                        Long.toString(idleTimeout.toMillis()));
                if (number(got.get(0)) == 1) {
                    break;
                }
                if (System.nanoTime() > deadline) {
                    throw new SessionStoreUnavailableException(
                            "session '" + sessionId + "' stayed locked for longer than " + wait, null);
                }
                Thread.sleep(pause + ThreadLocalRandom.current().nextLong(pause));
                pause = Math.min(50, pause * 2);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SessionStoreUnavailableException("interrupted while waiting for session '" + sessionId + "'", e);
        } catch (RedisException e) {
            // A timed-out SET may still run once Redis catches up; take our token back so the
            // session isn't left locked for the whole lease.
            releaseQuietly(keys, token);
            throw unavailable(e);
        }

        Snapshot snapshot = new Snapshot(hash(got.get(1)), strings(got.get(2)), withSources ? strings(got.get(3)) : List.of());
        Locked session = new Locked(snapshot);
        T result;
        try {
            result = work.apply(session);
        } catch (RuntimeException | Error e) {
            releaseQuietly(keys, token);
            throw e;
        }

        List<String> args = new ArrayList<>();
        args.add(token);
        args.add(Long.toString(clock.millis()));
        args.add(Long.toString(idleTimeout.toMillis()));
        args.add(Integer.toString(session.calls));
        args.add(Integer.toString(SessionState.MAX_EVIDENCE));
        args.add(keys.member());
        for (Evidence e : session.granted) {
            args.add(e.label().name());
            args.add(encode(e));
        }
        try {
            if (number(run(COMMIT, keys.forCommit(indexKey), args.toArray(String[]::new)).get(0)) != 1) {
                throw new SessionStoreUnavailableException("the lock on session '" + sessionId
                        + "' ran out before the call was recorded", null);
            }
        } catch (RedisException e) {
            releaseQuietly(keys, token);
            throw unavailable(e);
        }
        return result;
    }

    private void releaseQuietly(Keys keys, String token) {
        try {
            run(RELEASE, List.of(keys.lock()), token);
        } catch (RedisException ignored) {
            // Redis runs commands from one connection in order, so this still lands after the
            // command that timed out. If it doesn't, the lease runs out on its own.
        }
    }

    @Override
    public void addSources(String sessionId, List<DataSource> sources) {
        if (sources.isEmpty()) {
            return;
        }
        Keys keys = keys(sessionId);
        List<String> args = new ArrayList<>();
        args.add(Long.toString(clock.millis()));
        args.add(Long.toString(idleTimeout.toMillis()));
        args.add(Integer.toString(SessionState.MAX_SOURCES));
        args.add(keys.member());
        args.add(sessionId);
        sources.forEach(s -> args.add(encode(s)));
        try {
            run(ADD_SOURCES, List.of(keys.meta(), keys.sources(), indexKey), args.toArray(String[]::new));
        } catch (RedisException e) {
            throw unavailable(e);
        }
    }

    @Override
    public Optional<SessionState.View> view(String sessionId) {
        try {
            return read(keys(sessionId));
        } catch (RedisException e) {
            throw unavailable(e);
        }
    }

    @Override
    public List<SessionState.View> views() {
        try {
            redis.zremrangebyscore(indexKey, io.lettuce.core.Range.create(Double.NEGATIVE_INFINITY,
                    (double) clock.millis() - idleTimeout.toMillis()));
            List<SessionState.View> out = new ArrayList<>();
            for (String member : redis.zrevrange(indexKey, 0, MAX_LISTED - 1)) {
                read(keysFor(member)).ifPresent(out::add);
            }
            return out;
        } catch (RedisException e) {
            throw unavailable(e);
        }
    }

    /** INCR, and give a new window's counter an expiry so it cleans itself up. */
    private static final String COUNT = """
            local n = redis.call('INCR', KEYS[1])
            if n == 1 then redis.call('PEXPIRE', KEYS[1], ARGV[1]) end
            return {n}
            """;

    @Override
    public long countInWindow(String key, java.time.Duration window) {
        long length = Math.max(1, window.toMillis());
        long start = clock.millis() / length * length;
        try {
            return number(run(COUNT, List.of(prefix + "rate:{" + key + "}:" + start), Long.toString(length * 2)).get(0));
        } catch (RedisException e) {
            throw unavailable(e);
        }
    }

    @Override
    public Health health() {
        try {
            return "PONG".equals(redis.ping()) ? Health.up().build() : Health.down().build();
        } catch (RedisException e) {
            return Health.down(e).build();
        }
    }

    @PreDestroy
    void stop() {
        connection.close();
        client.shutdown();
    }

    // ---------------------------------------------------------------------------------------

    private Optional<SessionState.View> read(Keys keys) {
        List<Object> got = run(VIEW, List.of(keys.meta(), keys.evidence(), keys.sources()));
        if (number(got.get(0)) != 1) {
            return Optional.empty();
        }
        Map<String, String> meta = hash(got.get(1));
        Map<DataLabel, List<Evidence>> evidence = group(strings(got.get(2)));
        Map<DataLabel, Integer> totals = new EnumMap<>(DataLabel.class);
        for (DataLabel label : DataLabel.values()) {
            String total = meta.get("total:" + label.name());
            if (total != null) {
                totals.put(label, Integer.parseInt(total));
            }
        }
        return Optional.of(new SessionState.View(meta.get("id"), instant(meta.get("startedAt")),
                instant(meta.get("lastSeen")), Integer.parseInt(meta.getOrDefault("calls", "0")),
                totals, evidence, (int) number(got.get(3))));
    }

    @SuppressWarnings("unchecked")
    private List<Object> run(String script, List<String> keys, String... args) {
        String[] keyArray = keys.toArray(String[]::new);
        try {
            return (List<Object>) redis.evalsha(shas.get(script), ScriptOutputType.MULTI, keyArray, args);
        } catch (RedisNoScriptException e) {
            // Redis restarted or its script cache was flushed.
            shas.put(script, redis.scriptLoad(script));
            return (List<Object>) redis.evalsha(shas.get(script), ScriptOutputType.MULTI, keyArray, args);
        }
    }

    private SessionStoreUnavailableException unavailable(RedisException e) {
        return new SessionStoreUnavailableException("the session store (Redis) can't be reached: " + e.getMessage(), e);
    }

    private Keys keys(String sessionId) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(sessionId.getBytes(StandardCharsets.UTF_8));
            return keysFor(HexFormat.of().formatHex(digest, 0, 16));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Keys share a hash tag, so a future cluster client could keep one session on one node. */
    private Keys keysFor(String member) {
        String base = prefix + "s:{" + member + "}:";
        return new Keys(member, base + "lock", base + "meta", base + "evidence", base + "sources");
    }

    private record Keys(String member, String lock, String meta, String evidence, String sources) {
        List<String> forAcquire() {
            return List.of(lock, meta, evidence, sources);
        }

        List<String> forCommit(String index) {
            return List.of(lock, meta, evidence, sources, index);
        }
    }

    private record Snapshot(Map<String, String> meta, List<String> evidence, List<String> sources) {
    }

    private final class Locked implements LockedSession {
        private final Snapshot snapshot;
        private int calls;
        private final List<Evidence> granted = new ArrayList<>();

        Locked(Snapshot snapshot) {
            this.snapshot = snapshot;
            this.calls = Integer.parseInt(snapshot.meta().getOrDefault("calls", "0"));
        }

        @Override
        public int nextCall() {
            return ++calls;
        }

        @Override
        public Map<DataLabel, List<Evidence>> evidence() {
            return group(snapshot.evidence());
        }

        @Override
        public List<DataSource> sources() {
            return snapshot.sources().stream().map(RedisSessionStore.this::decodeSource).toList();
        }

        @Override
        public void grant(Evidence evidence) {
            granted.add(evidence);
        }
    }

    private Map<DataLabel, List<Evidence>> group(List<String> encoded) {
        Map<DataLabel, List<Evidence>> out = new EnumMap<>(DataLabel.class);
        for (String json : encoded) {
            Evidence e = decodeEvidence(json);
            out.computeIfAbsent(e.label(), l -> new ArrayList<>()).add(e);
        }
        out.replaceAll((label, list) -> List.copyOf(list));
        return out;
    }

    private String encode(Evidence e) {
        ObjectNode node = mapper.createObjectNode()
                .put("l", e.label().name()).put("u", e.upstream()).put("t", e.tool())
                .put("c", e.call()).put("a", e.at().toEpochMilli());
        return node.toString();
    }

    private Evidence decodeEvidence(String json) {
        JsonNode n = tree(json);
        return new Evidence(DataLabel.valueOf(n.path("l").asText()), n.path("u").asText(), n.path("t").asText(),
                n.path("c").asInt(), Instant.ofEpochMilli(n.path("a").asLong()));
    }

    private String encode(DataSource s) {
        ByteBuffer buffer = ByteBuffer.allocate(Long.BYTES * s.fingerprints().size());
        s.fingerprints().forEach(buffer::putLong);
        return mapper.createObjectNode()
                .put("l", s.label().name()).put("u", s.upstream()).put("t", s.tool())
                .put("c", s.call()).put("a", s.at().toEpochMilli())
                .put("f", Base64.getEncoder().encodeToString(buffer.array()))
                .toString();
    }

    private DataSource decodeSource(String json) {
        JsonNode n = tree(json);
        ByteBuffer buffer = ByteBuffer.wrap(Base64.getDecoder().decode(n.path("f").asText()));
        Set<Long> fingerprints = new HashSet<>(buffer.remaining() / Long.BYTES * 2);
        while (buffer.remaining() >= Long.BYTES) {
            fingerprints.add(buffer.getLong());
        }
        return new DataSource(DataLabel.valueOf(n.path("l").asText()), n.path("u").asText(), n.path("t").asText(),
                n.path("c").asInt(), Instant.ofEpochMilli(n.path("a").asLong()), fingerprints);
    }

    private JsonNode tree(String json) {
        try {
            return mapper.readTree(json);
        } catch (Exception e) {
            throw new SessionStoreUnavailableException("the session store returned data toolgate can't read", e);
        }
    }

    private static Instant instant(String millis) {
        return millis == null ? Instant.EPOCH : Instant.ofEpochMilli(Long.parseLong(millis));
    }

    private static long number(Object o) {
        return o instanceof Number n ? n.longValue() : Long.parseLong(String.valueOf(o));
    }

    @SuppressWarnings("unchecked")
    private static List<String> strings(Object o) {
        return o == null ? List.of() : (List<String>) (List<?>) o;
    }

    private static Map<String, String> hash(Object o) {
        List<String> flat = strings(o);
        Map<String, String> out = new HashMap<>();
        for (int i = 0; i + 1 < flat.size(); i += 2) {
            out.put(flat.get(i), flat.get(i + 1));
        }
        return out;
    }
}
