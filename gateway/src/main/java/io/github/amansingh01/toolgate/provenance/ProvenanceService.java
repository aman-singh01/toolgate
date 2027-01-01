package io.github.amansingh01.toolgate.provenance;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.amansingh01.toolgate.approval.ApprovalRequest;
import io.github.amansingh01.toolgate.approval.ApprovalService;
import io.github.amansingh01.toolgate.approval.CallKey;
import io.github.amansingh01.toolgate.config.ToolgateProperties;
import io.github.amansingh01.toolgate.provenance.RuleOfTwoPolicy.Verdict;
import io.github.amansingh01.toolgate.text.CanonicalJson;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * Follows data through an agent session. Before a call: decide with the Rule of Two, and hold the
 * call for a person if needed. After a call: fingerprint what an untrusted or private tool
 * returned, so later calls that carry it can be named in the reason.
 *
 * <p>Labels are granted when a call is allowed, not when its result arrives. So two calls fired
 * in parallel can't both slip through on the assumption that the other hasn't happened yet.
 */
@Service
public class ProvenanceService {

    private final ToolLabels toolLabels;
    private final SessionStore sessions;
    private final ApprovalService approvals;
    private final ToolgateProperties properties;
    private final ObjectMapper mapper;
    private final Clock clock;

    public ProvenanceService(ToolLabels toolLabels, SessionStore sessions, ApprovalService approvals,
                             ToolgateProperties properties, ObjectMapper mapper, Clock clock) {
        this.toolLabels = toolLabels;
        this.sessions = sessions;
        this.approvals = approvals;
        this.properties = properties;
        this.mapper = mapper;
        this.clock = clock;
    }

    /** What the allowed call carries forward to {@link #afterResult}. */
    public record Ticket(String agentSession, int call, Set<DataLabel> labels) {
    }

    public sealed interface Gate permits Allowed, Held {
    }

    /**
     * The call may go ahead. {@code note} is added to the audit reason (labels, an approval used);
     * {@code wouldHold} is set in monitor mode when STRICT would have held it.
     */
    public record Allowed(Ticket ticket, String note, String wouldHold, String approvedBy) implements Gate {

        public Allowed(Ticket ticket, String note, String wouldHold) {
            this(ticket, note, wouldHold, null);
        }
    }

    /** The call is held. {@code outcome} is APPROVAL_REQUIRED or APPROVAL_DENIED. */
    public record Held(String reason, String outcome, long approvalId) implements Gate {
    }

    public Gate beforeCall(String agentSession, String upstream, String tool, JsonNode arguments) {
        return beforeCall(agentSession, null, null, upstream, tool, arguments);
    }

    /**
     * @param agentName  the signed-in agent making the call, recorded on any approval request it opens
     * @param agentOwner the person who owns that agent, who may not approve its calls
     */
    public Gate beforeCall(String agentSession, String agentName, String agentOwner, String upstream, String tool,
                           JsonNode arguments) {
        PolicyMode mode = properties.policy().ruleOfTwo();
        Set<DataLabel> labels = toolLabels.labelsFor(upstream, tool, arguments);
        if (mode == PolicyMode.OFF) {
            return new Allowed(new Ticket(agentSession, 0, Set.of()), null, null);
        }
        boolean outbound = labels.contains(DataLabel.EXTERNAL);
        return sessions.locked(agentSession, outbound, session -> {
            int call = session.nextCall();
            List<Flow> flows = outbound
                    ? FlowScanner.scan(arguments, session.sources()) : List.of();
            PolicyMode decideAs = mode == PolicyMode.MONITOR ? PolicyMode.STRICT : mode;
            Verdict verdict = RuleOfTwoPolicy.evaluate(decideAs, session.evidence(), labels, upstream, tool, flows);

            if (!verdict.holds()) {
                grant(session, labels, upstream, tool, call);
                return new Allowed(new Ticket(agentSession, call, labels), labelNote(labels), null);
            }
            if (mode == PolicyMode.MONITOR) {
                grant(session, labels, upstream, tool, call);
                return new Allowed(new Ticket(agentSession, call, labels), labelNote(labels), verdict.reason());
            }

            CallKey key = new CallKey(agentSession, upstream, tool, CanonicalJson.sha256(arguments));
            var approved = approvals.consumeApproval(key);
            if (approved.isPresent()) {
                grant(session, labels, upstream, tool, call);
                ApprovalRequest a = approved.get();
                String note = join(labelNote(labels), "approved by " + a.getDecidedBy() + " (approval #" + a.getId() + ")");
                return new Allowed(new Ticket(agentSession, call, labels), note, null, a.getDecidedBy());
            }
            var denied = approvals.standingDenial(key);
            if (denied.isPresent()) {
                ApprovalRequest d = denied.get();
                String reason = "a person denied this exact call (approval #" + d.getId() + ", by " + d.getDecidedBy()
                        + (d.getNote() == null ? "" : ": " + d.getNote()) + ")";
                return new Held(reason, "APPROVAL_DENIED", d.getId());
            }
            ApprovalRequest pending = approvals.request(key, agentName, agentOwner, argumentsForReview(arguments), verdict.reason());
            String reason = verdict.reason() + " A person has to approve this exact call (approval #"
                    + pending.getId() + ").";
            return new Held(reason, "APPROVAL_REQUIRED", pending.getId());
        });
    }

    /** Fingerprints the result of an untrusted or private tool. */
    public void afterResult(Ticket ticket, String upstream, String tool, JsonNode result) {
        if (ticket == null || result == null) {
            return;
        }
        boolean untrusted = ticket.labels().contains(DataLabel.UNTRUSTED);
        boolean privateData = ticket.labels().contains(DataLabel.PRIVATE);
        if (!untrusted && !privateData) {
            return;
        }
        Set<Long> prints = Fingerprints.ofJson(result);
        if (prints.isEmpty()) {
            return;
        }
        Instant now = clock.instant();
        List<DataSource> found = new ArrayList<>(2);
        if (privateData) {
            found.add(new DataSource(DataLabel.PRIVATE, upstream, tool, ticket.call(), now, prints));
        }
        if (untrusted) {
            found.add(new DataSource(DataLabel.UNTRUSTED, upstream, tool, ticket.call(), now, prints));
        }
        sessions.addSources(ticket.agentSession(), found);
    }

    private void grant(SessionStore.LockedSession session, Set<DataLabel> labels, String upstream, String tool, int call) {
        Instant now = clock.instant();
        labels.forEach(label -> session.grant(new Evidence(label, upstream, tool, call, now)));
    }

    private String argumentsForReview(JsonNode arguments) {
        if (!properties.audit().storeArguments() || arguments == null || arguments.isMissingNode()) {
            return null;
        }
        try {
            String json = mapper.writeValueAsString(arguments);
            int max = properties.audit().maxArgumentChars();
            return json.length() <= max ? json : json.substring(0, max) + "…[truncated]";
        } catch (Exception e) {
            return null;
        }
    }

    private static String labelNote(Set<DataLabel> labels) {
        if (labels.isEmpty()) {
            return null;
        }
        return "labelled " + String.join(", ", labels.stream().sorted().map(l -> l.name().toLowerCase()).toList());
    }

    private static String join(String a, String b) {
        return a == null ? b : a + "; " + b;
    }
}
