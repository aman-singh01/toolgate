package io.github.amansingh01.toolgate.agents;

import io.github.amansingh01.toolgate.config.ToolgateProperties;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Remembers which agent opened each MCP session, so a session id only works for that agent.
 *
 * <p>The binding is written once, when the session is opened, and never changes, so each
 * instance keeps the ones it has seen in memory and asks the database only about sessions another
 * instance opened. Bindings older than {@code sessionBindingTtl} are deleted.
 */
@Component
public class SessionBindings {

    private static final Logger log = LoggerFactory.getLogger(SessionBindings.class);
    private static final int MAX_CACHED = 50_000;
    private static final long SWEEP_EVERY_NANOS = java.time.Duration.ofHours(1).toNanos();

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final ToolgateProperties properties;
    private final java.util.concurrent.atomic.AtomicLong lastSweep =
            new java.util.concurrent.atomic.AtomicLong(System.nanoTime());
    private final Map<String, String> owners = java.util.Collections.synchronizedMap(
            new LinkedHashMap<>(1024, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > MAX_CACHED;
                }
            });

    public SessionBindings(JdbcTemplate jdbc, Clock clock, ToolgateProperties properties) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.properties = properties;
    }

    /**
     * Records that {@code agent} opened this session. Returns the agent the session belongs to,
     * which is someone else only if another agent opened a session with the same id first.
     */
    public String bind(String upstream, String sessionId, String agent) {
        jdbc.update("INSERT INTO agent_session_binding (upstream, session_id, agent_name, created_at) "
                + "VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING", upstream, sessionId, agent,
                Timestamp.from(clock.instant()));
        String owner = owner(upstream, sessionId).orElse(agent);
        owners.put(key(upstream, sessionId), owner);
        forgetOldBindings();
        return owner;
    }

    /** The agent that opened this session, if toolgate knows it. */
    public Optional<String> owner(String upstream, String sessionId) {
        String key = key(upstream, sessionId);
        String cached = owners.get(key);
        if (cached != null) {
            return Optional.of(cached);
        }
        Optional<String> owner = jdbc.query("SELECT agent_name FROM agent_session_binding WHERE upstream = ? AND session_id = ?",
                (rs, n) -> rs.getString(1), upstream, sessionId).stream().findFirst();
        owner.ifPresent(o -> owners.put(key, o));
        return owner;
    }

    /** Deletes old bindings, at most once an hour, on the way through {@link #bind}. */
    private void forgetOldBindings() {
        long now = System.nanoTime();
        long last = lastSweep.get();
        if (now - last < SWEEP_EVERY_NANOS || !lastSweep.compareAndSet(last, now)) {
            return;
        }
        Instant cutoff = clock.instant().minus(properties.agents().sessionBindingTtl());
        int deleted = jdbc.update("DELETE FROM agent_session_binding WHERE created_at < ?", Timestamp.from(cutoff));
        if (deleted > 0) {
            log.debug("forgot {} session bindings older than {}", deleted, properties.agents().sessionBindingTtl());
        }
    }

    private static String key(String upstream, String sessionId) {
        return upstream + "\n" + sessionId;
    }
}
