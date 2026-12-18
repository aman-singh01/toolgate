package io.github.amansingh01.toolgate.provenance;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/**
 * What one agent session has touched so far. Every read and write goes through {@link #lock}, so
 * a decision and the labels it grants happen as one step even when the agent fires calls in
 * parallel. A ReentrantLock rather than synchronized, so a virtual thread waiting on the database
 * inside the lock doesn't pin its carrier thread.
 */
public final class SessionState {

    /** Oldest fingerprinted results are dropped beyond this, to bound memory per session. */
    static final int MAX_SOURCES = 200;
    /** Evidence kept per label, for the reasons shown to people. */
    static final int MAX_EVIDENCE = 20;

    final ReentrantLock lock = new ReentrantLock();
    private final String id;
    private final Instant startedAt;
    private volatile Instant lastSeen;
    private int calls;
    private final Map<DataLabel, List<Evidence>> evidence = new EnumMap<>(DataLabel.class);
    private final Map<DataLabel, Integer> evidenceTotals = new EnumMap<>(DataLabel.class);
    private final Deque<DataSource> sources = new ArrayDeque<>();

    SessionState(String id, Instant now) {
        this.id = id;
        this.startedAt = now;
        this.lastSeen = now;
    }

    public String id() {
        return id;
    }

    Instant lastSeen() {
        return lastSeen;
    }

    void touch(Instant now) {
        lastSeen = now;
    }

    /** Caller holds the lock. */
    int nextCall() {
        return ++calls;
    }

    /** Caller holds the lock. A copy of what the session holds, label by label. */
    Map<DataLabel, List<Evidence>> evidence() {
        Map<DataLabel, List<Evidence>> copy = new EnumMap<>(DataLabel.class);
        evidence.forEach((label, list) -> copy.put(label, List.copyOf(list)));
        return copy;
    }

    /** Caller holds the lock. */
    void grant(Evidence e) {
        List<Evidence> list = evidence.computeIfAbsent(e.label(), l -> new ArrayList<>());
        evidenceTotals.merge(e.label(), 1, Integer::sum);
        if (list.size() < MAX_EVIDENCE) {
            list.add(e);
        }
    }

    /** Caller holds the lock. */
    List<DataSource> sources() {
        return List.copyOf(sources);
    }

    /** Caller holds the lock. */
    void addSource(DataSource source) {
        sources.addLast(source);
        while (sources.size() > MAX_SOURCES) {
            sources.removeFirst();
        }
    }

    /** A read-only view for the admin API: labels and where they came from, never data. */
    public record View(String session, Instant startedAt, Instant lastSeen, int calls,
                       Map<DataLabel, Integer> callsByLabel, Map<DataLabel, List<Evidence>> evidence,
                       int fingerprintedResults) {
    }

    View view() {
        lock.lock();
        try {
            Map<DataLabel, Integer> totals = new EnumMap<>(DataLabel.class);
            totals.putAll(evidenceTotals);
            return new View(id, startedAt, lastSeen, calls, totals, evidence(), sources.size());
        } finally {
            lock.unlock();
        }
    }
}
