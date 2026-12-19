package io.github.amansingh01.toolgate.audit;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.amansingh01.toolgate.config.ToolgateProperties;
import io.github.amansingh01.toolgate.config.ToolgateProperties.AuditWriteMode;
import io.github.amansingh01.toolgate.metrics.GatewayMetrics;
import java.time.Clock;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Records decisions. In BATCHED mode {@link #record} only queues the row, and {@link AuditWriter}
 * stores it a few milliseconds later together with others; in SYNC mode it is stored before
 * {@link #record} returns. Admin actions use {@link #recordDurably}, which always waits.
 */
@Service
public class AuditService {

    private static final Logger log = LoggerFactory.getLogger(AuditService.class);
    /** How long an admin action or an audit read waits for the queue to drain. */
    static final Duration FLUSH_TIMEOUT = Duration.ofSeconds(10);

    private final AuditWriter writer;
    private final ToolgateProperties properties;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final GatewayMetrics metrics;
    private final boolean batched;

    public AuditService(AuditWriter writer, ToolgateProperties properties, ObjectMapper mapper, Clock clock,
                        GatewayMetrics metrics) {
        this.writer = writer;
        this.properties = properties;
        this.mapper = mapper;
        this.clock = clock;
        this.metrics = metrics;
        this.batched = properties.audit().writeMode() == AuditWriteMode.BATCHED;
    }

    /**
     * Records one decision. Throws {@link AuditUnavailableException} if it can't be recorded in
     * time, so the caller refuses the call instead of acting without a record.
     */
    public void record(AuditEntry entry) {
        AuditRow row = toRow(entry);
        if (batched) {
            writer.enqueue(row);
        } else {
            writer.writeNow(row);
        }
        metrics.decision(entry.decision(), entry.upstream());
        log.info("audit upstream={} session={} method={} tool={} decision={} reason=\"{}\"",
                entry.upstream(), entry.sessionId(), entry.method(), entry.toolName(), entry.decision(), entry.reason());
    }

    /** Records an admin action and waits until it is stored, whatever the write mode. */
    public void recordDurably(AuditEntry entry) {
        AuditRow row = toRow(entry);
        if (batched) {
            long seq = writer.enqueue(row);
            if (!writer.awaitWritten(seq, FLUSH_TIMEOUT)) {
                throw new AuditUnavailableException("the audit log did not store this action within "
                        + FLUSH_TIMEOUT.toSeconds() + " s");
            }
        } else {
            writer.writeNow(row);
        }
        metrics.decision(entry.decision(), entry.upstream());
        log.info("audit upstream={} decision={} reason=\"{}\"", entry.upstream(), entry.decision(), entry.reason());
    }

    /** Waits until every decision recorded so far on this instance is stored, so a read sees it. */
    public void flush() {
        if (batched && !writer.flush(FLUSH_TIMEOUT)) {
            throw new AuditUnavailableException("the audit log did not catch up within "
                    + FLUSH_TIMEOUT.toSeconds() + " s");
        }
    }

    private AuditRow toRow(AuditEntry entry) {
        return new AuditRow(clock.instant(), entry.sessionId(), entry.upstream(), entry.method(),
                entry.rpcId(), entry.toolName(), entry.decision(), entry.reason(), arguments(entry),
                entry.upstreamStatus(), entry.durationMs(), entry.agentSession(), entry.actor(), entry.agentName());
    }

    private String arguments(AuditEntry entry) {
        if (!properties.audit().storeArguments() || entry.arguments() == null) {
            return null;
        }
        try {
            String json = mapper.writeValueAsString(entry.arguments());
            int max = properties.audit().maxArgumentChars();
            return json.length() <= max ? json : json.substring(0, max) + "…[truncated]";
        } catch (Exception e) {
            return "[unserialisable]";
        }
    }
}
