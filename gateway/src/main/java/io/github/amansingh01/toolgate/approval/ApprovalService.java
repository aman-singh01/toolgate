package io.github.amansingh01.toolgate.approval;

import io.github.amansingh01.toolgate.config.ToolgateProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Human approval for calls the Rule of Two held. The agent is never left hanging on an open HTTP
 * request: the held call fails at once with an approval id, a person approves or denies it through
 * the admin API, and the agent's next identical call goes through once if it was approved.
 */
@Service
public class ApprovalService {


    private final ApprovalRepository requests;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final Duration ttl;

    private final boolean allowSelfApproval;

    public ApprovalService(ApprovalRepository requests, TransactionTemplate tx, Clock clock,
                           ToolgateProperties properties) {
        this.requests = requests;
        this.tx = tx;
        this.clock = clock;
        this.ttl = properties.policy().approvalTtl();
        this.allowSelfApproval = properties.policy().allowSelfApproval();
    }

    /** Uses up an approval for exactly this call, if there is a live one. */
    public Optional<ApprovalRequest> consumeApproval(CallKey key) {
        try {
            return tx.execute(status -> {
                Instant now = clock.instant();
                Optional<ApprovalRequest> found = find(key, EnumSet.of(ApprovalStatus.APPROVED));
                if (found.isEmpty()) {
                    return Optional.<ApprovalRequest>empty();
                }
                ApprovalRequest approval = found.get();
                if (approval.expiredAt(now)) {
                    approval.markExpired();
                    return Optional.<ApprovalRequest>empty();
                }
                approval.markUsed(now);
                return Optional.of(requests.saveAndFlush(approval));
            });
        } catch (ObjectOptimisticLockingFailureException e) {
            return Optional.empty(); // another call used it first
        }
    }

    /** A denial of exactly this call that still stands. */
    public Optional<ApprovalRequest> standingDenial(CallKey key) {
        Instant now = clock.instant();
        return find(key, EnumSet.of(ApprovalStatus.DENIED)).filter(d -> !d.expiredAt(now));
    }

    /** The open request for this call, or a new one. Repeating a held call doesn't pile up requests. */
    public ApprovalRequest request(CallKey key, String arguments, String reason) {
        return request(key, null, arguments, reason);
    }

    public ApprovalRequest request(CallKey key, String agentName, String arguments, String reason) {
        return request(key, agentName, null, arguments, reason);
    }

    /** @param agentOwner who owns the agent that made the call; that person may not approve it */
    public ApprovalRequest request(CallKey key, String agentName, String agentOwner, String arguments, String reason) {
        for (int attempt = 1; ; attempt++) {
            try {
                return tx.execute(status -> {
                    Instant now = clock.instant();
                    Optional<ApprovalRequest> pending = find(key, EnumSet.of(ApprovalStatus.PENDING));
                    if (pending.isPresent()) {
                        if (!pending.get().expiredAt(now)) {
                            return pending.get();
                        }
                        pending.get().markExpired();
                        requests.saveAndFlush(pending.get());
                    }
                    return requests.saveAndFlush(new ApprovalRequest(key, agentName, agentOwner, arguments, reason, now, now.plus(ttl)));
                });
            } catch (DataIntegrityViolationException | ObjectOptimisticLockingFailureException e) {
                // Another instance opened the same request at the same moment; read theirs.
                if (attempt >= 3) {
                    throw e;
                }
            }
        }
    }

    public ApprovalRequest approve(long id, String by, String note) {
        return decide(id, ApprovalStatus.APPROVED, by, note);
    }

    public ApprovalRequest deny(long id, String by, String note) {
        return decide(id, ApprovalStatus.DENIED, by, note);
    }

    private ApprovalRequest decide(long id, ApprovalStatus decision, String by, String note) {
        try {
            return tx.execute(status -> {
                Instant now = clock.instant();
                ApprovalRequest request = requests.findById(id)
                        .orElseThrow(() -> new NoSuchElementException("no approval request " + id));
                if (request.getStatus() == ApprovalStatus.PENDING && request.expiredAt(now)) {
                    request.markExpired();
                    requests.saveAndFlush(request);
                    throw new ApprovalConflictException("approval request " + id + " expired at "
                            + request.getExpiresAt() + "; the agent has to make the call again");
                }
                if (request.getStatus() != ApprovalStatus.PENDING) {
                    throw new ApprovalConflictException("approval request " + id + " is already "
                            + request.getStatus().name().toLowerCase());
                }
                if (decision == ApprovalStatus.APPROVED && !allowSelfApproval && by.equals(request.getAgentOwner())) {
                    // Separation of duties: an agent's owner is the person its hijacker would most
                    // likely have the credentials of, and the one least likely to say no.
                    throw new SelfApprovalException("you own the agent '" + request.getAgentName()
                            + "' that made this call, so another approver has to approve it (you can still deny it)");
                }
                request.decide(decision, by, blankToNull(note), now, now.plus(ttl));
                return requests.saveAndFlush(request);
            });
        } catch (ObjectOptimisticLockingFailureException e) {
            throw new ApprovalConflictException("approval request " + id + " was decided by someone else just now");
        }
    }

    public Optional<ApprovalRequest> get(long id) {
        return requests.findById(id);
    }

    public List<ApprovalRequest> list(ApprovalStatus status, String agentSession) {
        if (agentSession != null) {
            return requests.findByAgentSessionOrderByIdDesc(agentSession).stream()
                    .filter(r -> status == null || r.getStatus() == status).toList();
        }
        return status == null ? requests.findTop200ByOrderByIdDesc() : requests.findByStatusOrderByIdDesc(status);
    }

    private Optional<ApprovalRequest> find(CallKey key, EnumSet<ApprovalStatus> statuses) {
        return requests.findFirstByAgentSessionAndUpstreamAndToolNameAndArgumentsHashAndStatusInOrderByIdDesc(
                key.agentSession(), key.upstream(), key.toolName(), key.argumentsHash(), statuses);
    }

    private static String blankToNull(String text) {
        return text == null || text.isBlank() ? null : text.strip();
    }
}
