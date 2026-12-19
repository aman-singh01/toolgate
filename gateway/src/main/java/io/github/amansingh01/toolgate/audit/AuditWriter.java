package io.github.amansingh01.toolgate.audit;

import io.github.amansingh01.toolgate.config.ToolgateProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.annotation.PreDestroy;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.NonTransientDataAccessException;
import org.springframework.dao.NonTransientDataAccessResourceException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Stores audit rows in batches. Request threads put rows on a bounded queue; one writer thread
 * takes whatever has piled up (up to {@code batchSize}) and inserts it in a single transaction.
 *
 * <p>There is no timer: while one batch is being written the next one collects, so under light
 * load each row is written almost at once and under heavy load batches grow by themselves
 * ("smart batching"). One writer keeps rows in the order they were decided.
 *
 * <p>Failure handling, in order of preference:
 * <ul>
 *   <li>a batch that fails is retried row by row, so one bad row can't hold up the rest;</li>
 *   <li>a database that is down is retried with backoff while the queue absorbs new rows;</li>
 *   <li>once the oldest unwritten row is older than {@code maxLag}, or the queue stays full,
 *       {@link #enqueue} throws and the call is refused: toolgate fails closed rather than act
 *       without a record.</li>
 * </ul>
 */
@Component
public class AuditWriter {

    private static final Logger log = LoggerFactory.getLogger(AuditWriter.class);

    static final String INSERT = "INSERT INTO audit_event (occurred_at, session_id, upstream, method, rpc_id, "
            + "tool_name, decision, reason, arguments, upstream_status, duration_ms, agent_session, actor, agent_name) "
            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private record Pending(AuditRow row, long seq, long enqueuedNanos) {
    }

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final int batchSize;
    private final long maxLagNanos;
    private final long enqueueTimeoutNanos;
    private final BlockingQueue<Pending> queue;

    /** Assigning a sequence number and queueing happen under one lock, so queue order is seq order. */
    private final ReentrantLock enqueueLock = new ReentrantLock();
    private long lastEnqueued;

    /** Highest sequence number stored (or given up on); {@link #flush} waits on it. */
    private final ReentrantLock progressLock = new ReentrantLock();
    private final Condition progressed = progressLock.newCondition();
    private volatile long lastWritten;
    /** When the batch being written was queued (its oldest row), or 0 when idle. */
    private volatile long inFlightSince;

    private final Thread writer;
    private volatile boolean running = true;

    private final Counter rowsWritten;
    private final Counter writeFailures;
    private final Counter rowsDropped;
    private final Counter refused;
    private final DistributionSummary batchSizes;
    private final Timer batchTimer;

    public AuditWriter(JdbcTemplate jdbc, TransactionTemplate tx, ToolgateProperties properties,
                       MeterRegistry registry) {
        this.jdbc = jdbc;
        this.tx = tx;
        ToolgateProperties.Audit audit = properties.audit();
        this.batchSize = audit.batchSize();
        this.maxLagNanos = audit.maxLag().toNanos();
        this.enqueueTimeoutNanos = audit.enqueueTimeout().toNanos();
        this.queue = new ArrayBlockingQueue<>(audit.queueCapacity());

        Gauge.builder("toolgate.audit.queue", queue, BlockingQueue::size)
                .description("Audit rows waiting to be written").register(registry);
        Gauge.builder("toolgate.audit.lag", this, w -> w.lagNanos() / 1e9)
                .description("Age of the oldest audit row not yet written, in seconds").baseUnit("seconds")
                .register(registry);
        this.rowsWritten = Counter.builder("toolgate.audit.rows").description("Audit rows written")
                .register(registry);
        this.writeFailures = Counter.builder("toolgate.audit.write.failures")
                .description("Audit batches that failed and were retried").register(registry);
        this.rowsDropped = Counter.builder("toolgate.audit.rows.dropped")
                .description("Audit rows the database rejected on their own (logged in full)").register(registry);
        this.refused = Counter.builder("toolgate.audit.refused")
                .description("Calls refused because the audit log was too far behind").register(registry);
        this.batchSizes = DistributionSummary.builder("toolgate.audit.batch.size")
                .description("Rows per audit batch").register(registry);
        this.batchTimer = Timer.builder("toolgate.audit.batch.write")
                .description("Time to write one audit batch").register(registry);

        this.writer = Thread.ofPlatform().name("toolgate-audit-writer").daemon(true).unstarted(this::run);
        this.writer.start();
    }

    /**
     * Queues a row for the writer. Throws {@link AuditUnavailableException} when the log is too
     * far behind to accept more decisions.
     *
     * @return the row's sequence number, for {@link #awaitWritten}
     */
    long enqueue(AuditRow row) {
        if (!running) {
            throw new AuditUnavailableException("toolgate is shutting down");
        }
        long lag = lagNanos();
        if (lag > maxLagNanos) {
            refused.increment();
            throw new AuditUnavailableException("the audit log is " + Duration.ofNanos(lag).toMillis()
                    + " ms behind, more than the allowed " + Duration.ofNanos(maxLagNanos).toMillis() + " ms");
        }
        enqueueLock.lock();
        try {
            long seq = lastEnqueued + 1;
            if (!queue.offer(new Pending(row, seq, System.nanoTime()), enqueueTimeoutNanos, TimeUnit.NANOSECONDS)) {
                refused.increment();
                throw new AuditUnavailableException("the audit queue stayed full for "
                        + Duration.ofNanos(enqueueTimeoutNanos).toMillis() + " ms");
            }
            lastEnqueued = seq;
            return seq;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AuditUnavailableException("interrupted while queueing an audit row");
        } finally {
            enqueueLock.unlock();
        }
    }

    /** Writes one row now, in its own transaction. Used in SYNC mode. Throws if the database fails. */
    void writeNow(AuditRow row) {
        tx.executeWithoutResult(status -> jdbc.update(INSERT, ps -> bind(ps, row)));
        rowsWritten.increment();
    }

    /** Waits until every row queued so far is stored. Returns false on timeout. */
    public boolean flush(Duration timeout) {
        long target;
        enqueueLock.lock();
        try {
            target = lastEnqueued;
        } finally {
            enqueueLock.unlock();
        }
        return awaitWritten(target, timeout);
    }

    boolean awaitWritten(long seq, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        progressLock.lock();
        try {
            while (lastWritten < seq) {
                long left = deadline - System.nanoTime();
                if (left <= 0) {
                    return false;
                }
                progressed.awaitNanos(left);
            }
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } finally {
            progressLock.unlock();
        }
    }

    /** How long the oldest row not yet stored has been waiting; 0 when nothing is waiting. */
    long lagNanos() {
        long now = System.nanoTime();
        long since = inFlightSince;
        if (since == 0) {
            Pending head = queue.peek();
            since = head == null ? 0 : head.enqueuedNanos();
        }
        return since == 0 ? 0 : now - since;
    }

    int queued() {
        return queue.size();
    }

    private void run() {
        List<Pending> batch = new ArrayList<>(batchSize);
        while (running || !queue.isEmpty()) {
            try {
                Pending first = queue.poll(100, TimeUnit.MILLISECONDS);
                if (first == null) {
                    continue;
                }
                batch.add(first);
                queue.drainTo(batch, batchSize - 1);
                inFlightSince = first.enqueuedNanos();
                long lastSeq = batch.getLast().seq();
                try {
                    writeWithRetry(batch);
                } catch (RuntimeException e) {
                    log.error("Audit writer hit an unexpected error; these rows were not written: {}",
                            batch.stream().map(p -> p.row().toString()).toList(), e);
                }
                markWritten(lastSeq);
            } catch (InterruptedException e) {
                // only poll() can be interrupted here; the loop goes on draining
            } finally {
                inFlightSince = 0;
                batch.clear();
            }
        }
    }

    /**
     * A problem with one of the rows (a constraint, a value that can't be bound), as opposed to
     * reaching the database. Spring files "can't get a connection" under non-transient too, and
     * failing to open a transaction isn't a DataAccessException at all, so both count as
     * connection problems here: those are retried, never dropped.
     */
    static boolean isDataProblem(RuntimeException e) {
        if (e instanceof TransactionException) {
            return false;
        }
        if (e instanceof DataAccessException) {
            return e instanceof NonTransientDataAccessException && !(e instanceof NonTransientDataAccessResourceException);
        }
        return true;
    }

    /** Writes the batch, removing rows from it as they are stored. Returns when it is empty. */
    private void writeWithRetry(List<Pending> batch) {
        long backoffMillis = 50;
        boolean oneByOne = false;
        for (int attempt = 1; ; attempt++) {
            try {
                if (oneByOne) {
                    writeOneByOne(batch);
                } else {
                    writeBatch(batch);
                    batch.clear();
                }
                return;
            } catch (RuntimeException e) {
                writeFailures.increment();
                if (isDataProblem(e)) {
                    // Something in the data, not the connection: find the row and keep the rest.
                    oneByOne = true;
                    continue;
                }
                if (!running && attempt >= 3) {
                    log.error("Shutting down with the database unavailable; {} audit rows were not written: {}",
                            batch.size(), batch.stream().map(p -> p.row().toString()).toList());
                    return;
                }
                log.warn("Writing {} audit rows failed (attempt {}), retrying in {} ms: {}",
                        batch.size(), attempt, backoffMillis, rootMessage(e));
                sleep(backoffMillis);
                backoffMillis = Math.min(2_000, backoffMillis * 2);
            }
        }
    }

    private static String rootMessage(Throwable e) {
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return root.getMessage();
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void writeBatch(List<Pending> batch) {
        long started = System.nanoTime();
        tx.executeWithoutResult(status -> jdbc.batchUpdate(INSERT, batch, batch.size(),
                (ps, pending) -> bind(ps, pending.row())));
        batchTimer.record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
        batchSizes.record(batch.size());
        rowsWritten.increment(batch.size());
    }

    /** Stores rows one at a time, dropping (and logging) only a row the database rejects on its own. */
    private void writeOneByOne(List<Pending> batch) {
        for (var it = batch.iterator(); it.hasNext(); ) {
            Pending pending = it.next();
            try {
                writeNow(pending.row());
            } catch (RuntimeException e) {
                if (!isDataProblem(e)) {
                    throw e; // lost the database: retry what is left
                }
                rowsDropped.increment();
                log.error("The database rejected an audit row, so it is only in this log: {} ({})",
                        pending.row(), rootMessage(e));
            }
            it.remove();
        }
    }

    private void markWritten(long seq) {
        progressLock.lock();
        try {
            lastWritten = Math.max(lastWritten, seq);
            progressed.signalAll();
        } finally {
            progressLock.unlock();
        }
    }

    private static void bind(PreparedStatement ps, AuditRow row) throws SQLException {
        ps.setTimestamp(1, Timestamp.from(row.occurredAt()));
        ps.setString(2, row.sessionId());
        ps.setString(3, row.upstream());
        ps.setString(4, row.method());
        ps.setString(5, row.rpcId());
        ps.setString(6, row.toolName());
        ps.setString(7, row.decision().name());
        ps.setString(8, row.reason());
        ps.setString(9, row.arguments());
        if (row.upstreamStatus() == null) {
            ps.setNull(10, Types.INTEGER);
        } else {
            ps.setInt(10, row.upstreamStatus());
        }
        if (row.durationMs() == null) {
            ps.setNull(11, Types.BIGINT);
        } else {
            ps.setLong(11, row.durationMs());
        }
        ps.setString(12, row.agentSession());
        ps.setString(13, row.actor());
        ps.setString(14, row.agentName());
    }

    /** Writes everything still queued before the database connection pool closes. */
    @PreDestroy
    void stop() throws InterruptedException {
        running = false;
        writer.join(Duration.ofSeconds(30));
        if (writer.isAlive()) {
            log.error("Audit writer did not finish in time; {} rows still queued", queue.size());
        }
    }
}
