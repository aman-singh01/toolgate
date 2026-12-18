package io.github.amansingh01.toolgate.audit;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.amansingh01.toolgate.config.ToolgateProperties;
import io.github.amansingh01.toolgate.metrics.GatewayMetrics;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuditService {

    private static final Logger log = LoggerFactory.getLogger(AuditService.class);

    private final AuditEventRepository events;
    private final ToolgateProperties properties;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final GatewayMetrics metrics;

    public AuditService(AuditEventRepository events, ToolgateProperties properties, ObjectMapper mapper, Clock clock,
                        GatewayMetrics metrics) {
        this.events = events;
        this.properties = properties;
        this.mapper = mapper;
        this.clock = clock;
        this.metrics = metrics;
    }

    /**
     * Stores an event in its own transaction, so a decision is recorded even if the work around
     * it fails afterwards.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public AuditEvent record(AuditEntry entry) {
        AuditEvent event = new AuditEvent(clock.instant(), entry.sessionId(), entry.upstream(), entry.method(),
                entry.rpcId(), entry.toolName(), entry.decision(), entry.reason(), arguments(entry),
                entry.upstreamStatus(), entry.durationMs(), entry.agentSession());
        AuditEvent saved = events.save(event);
        metrics.decision(entry.decision(), entry.upstream());
        log.info("audit upstream={} session={} method={} tool={} decision={} reason=\"{}\"",
                entry.upstream(), entry.sessionId(), entry.method(), entry.toolName(), entry.decision(), entry.reason());
        return saved;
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
