package io.github.amansingh01.toolgate.provenance;

import io.github.amansingh01.toolgate.config.ToolgateProperties;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Sessions held in this process's memory: the fastest store, but each toolgate instance only
 * sees the calls that reached it. Sessions idle for longer than the configured timeout are
 * dropped, together with their fingerprints.
 */
@Component
@ConditionalOnProperty(prefix = "toolgate.sessions", name = "store", havingValue = "MEMORY", matchIfMissing = true)
public class InMemorySessionStore implements SessionStore {

    private final ConcurrentMap<String, SessionState> sessions = new ConcurrentHashMap<>();
    private final Clock clock;
    private final Duration idleTimeout;
    private final ScheduledExecutorService sweeper = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "toolgate-session-sweeper");
        t.setDaemon(true);
        return t;
    });

    public InMemorySessionStore(ToolgateProperties properties, Clock clock) {
        this.clock = clock;
        this.idleTimeout = properties.policy().sessionIdleTimeout();
        long period = Math.max(1, Math.min(60, idleTimeout.toSeconds() / 4));
        sweeper.scheduleAtFixedRate(this::sweep, period, period, TimeUnit.SECONDS);
    }

    @Override
    public <T> T locked(String sessionId, boolean withSources, Function<LockedSession, T> work) {
        SessionState state = session(sessionId);
        state.lock.lock();
        try {
            return work.apply(new LockedSession() {
                @Override
                public int nextCall() {
                    return state.nextCall();
                }

                @Override
                public Map<DataLabel, List<Evidence>> evidence() {
                    return state.evidence();
                }

                @Override
                public List<DataSource> sources() {
                    return withSources ? state.sources() : List.of();
                }

                @Override
                public void grant(Evidence evidence) {
                    state.grant(evidence);
                }
            });
        } finally {
            state.lock.unlock();
        }
    }

    @Override
    public void addSources(String sessionId, List<DataSource> sources) {
        SessionState state = session(sessionId);
        state.lock.lock();
        try {
            sources.forEach(state::addSource);
        } finally {
            state.lock.unlock();
        }
    }

    private SessionState session(String id) {
        Instant now = clock.instant();
        SessionState state = sessions.computeIfAbsent(id, key -> new SessionState(key, now));
        state.touch(now);
        return state;
    }

    @Override
    public Optional<SessionState.View> view(String id) {
        return Optional.ofNullable(sessions.get(id)).map(SessionState::view);
    }

    @Override
    public List<SessionState.View> views() {
        return sessions.values().stream().map(SessionState::view)
                .sorted(Comparator.comparing(SessionState.View::lastSeen).reversed()).toList();
    }

    void sweep() {
        Instant cutoff = clock.instant().minus(idleTimeout);
        sessions.values().removeIf(s -> s.lastSeen().isBefore(cutoff));
        long now = clock.millis();
        // Windows are at most a few minutes long; anything older than an hour is finished.
        windows.values().removeIf(w -> w.start() < now - 3_600_000L);
    }

    private record Window(long start, long count) {
    }

    private final ConcurrentMap<String, Window> windows = new ConcurrentHashMap<>();

    @Override
    public long countInWindow(String key, Duration window) {
        long length = Math.max(1, window.toMillis());
        long start = clock.millis() / length * length;
        Window updated = windows.compute(key, (k, w) -> w == null || w.start() != start
                ? new Window(start, 1) : new Window(start, w.count() + 1));
        return updated.count();
    }

    @PreDestroy
    void stop() {
        sweeper.shutdownNow();
    }
}
