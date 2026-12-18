package io.github.amansingh01.toolgate.provenance;

import io.github.amansingh01.toolgate.config.ToolgateProperties;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

/**
 * Per-session provenance, held in memory. Sessions idle for longer than the configured timeout are
 * dropped, together with their fingerprints.
 */
@Component
public class SessionLedger {

    private final ConcurrentMap<String, SessionState> sessions = new ConcurrentHashMap<>();
    private final Clock clock;
    private final Duration idleTimeout;
    private final ScheduledExecutorService sweeper = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "toolgate-session-sweeper");
        t.setDaemon(true);
        return t;
    });

    public SessionLedger(ToolgateProperties properties, Clock clock) {
        this.clock = clock;
        this.idleTimeout = properties.policy().sessionIdleTimeout();
        long period = Math.max(1, Math.min(60, idleTimeout.toSeconds() / 4));
        sweeper.scheduleAtFixedRate(this::sweep, period, period, TimeUnit.SECONDS);
    }

    public SessionState session(String id) {
        Instant now = clock.instant();
        SessionState state = sessions.computeIfAbsent(id, key -> new SessionState(key, now));
        state.touch(now);
        return state;
    }

    public Optional<SessionState.View> view(String id) {
        return Optional.ofNullable(sessions.get(id)).map(SessionState::view);
    }

    public List<SessionState.View> views() {
        return sessions.values().stream().map(SessionState::view)
                .sorted(Comparator.comparing(SessionState.View::lastSeen).reversed()).toList();
    }

    void sweep() {
        Instant cutoff = clock.instant().minus(idleTimeout);
        sessions.values().removeIf(s -> s.lastSeen().isBefore(cutoff));
    }

    @PreDestroy
    void stop() {
        sweeper.shutdownNow();
    }
}
