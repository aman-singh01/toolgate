package io.github.amansingh01.toolgate.admin;

import io.github.amansingh01.toolgate.approval.ApprovalConflictException;
import io.github.amansingh01.toolgate.approval.ApprovalRequest;
import io.github.amansingh01.toolgate.approval.ApprovalService;
import io.github.amansingh01.toolgate.approval.ApprovalStatus;
import io.github.amansingh01.toolgate.audit.AuditDecision;
import io.github.amansingh01.toolgate.audit.AuditEntry;
import io.github.amansingh01.toolgate.audit.AuditService;
import java.security.Principal;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Lets a person decide calls that the Rule of Two held. Viewers can read held calls; approvers and
 * admins can decide them, and the audit log records who did. An approval covers one retry of the
 * exact same call (same session, tool and arguments).
 */
@RestController
@RequestMapping("/admin/approvals")
public class ApprovalAdminController {

    private final ApprovalService approvals;
    private final AuditService audit;

    public ApprovalAdminController(ApprovalService approvals, AuditService audit) {
        this.approvals = approvals;
        this.audit = audit;
    }

    public record Decision(String note) {
    }

    public record ApprovalView(long id, String session, String agent, String agentOwner, String upstream, String tool, String reason,
                               String arguments, String argumentsHash, ApprovalStatus status,
                               Instant requestedAt, Instant expiresAt, Instant decidedAt, String decidedBy,
                               String note, Instant usedAt) {

        static ApprovalView of(ApprovalRequest r) {
            return new ApprovalView(r.getId(), r.getAgentSession(), r.getAgentName(), r.getAgentOwner(), r.getUpstream(), r.getToolName(), r.getReason(),
                    r.getArguments(), r.getArgumentsHash(), r.getStatus(), r.getRequestedAt(), r.getExpiresAt(),
                    r.getDecidedAt(), r.getDecidedBy(), r.getNote(), r.getUsedAt());
        }
    }

    @GetMapping
    public List<ApprovalView> list(@RequestParam(required = false) String status,
                                   @RequestParam(required = false) String session) {
        ApprovalStatus wanted = status == null || status.isBlank() ? null : parse(status);
        String forSession = session == null || session.isBlank() ? null : session;
        return approvals.list(wanted, forSession).stream().map(ApprovalView::of).toList();
    }

    @GetMapping("/{id}")
    public ApprovalView get(@PathVariable long id) {
        return approvals.get(id).map(ApprovalView::of)
                .orElseThrow(() -> new NoSuchElementException("no approval request " + id));
    }

    @PostMapping("/{id}/approve")
    public ApprovalView approve(@PathVariable long id, @RequestBody(required = false) Decision decision,
                                Principal who) {
        ApprovalRequest request;
        try {
            request = approvals.approve(id, who.getName(), note(decision));
        } catch (io.github.amansingh01.toolgate.approval.SelfApprovalException e) {
            approvals.get(id).ifPresent(r -> audit.recordDurably(entry(r, AuditDecision.SELF_APPROVAL_REFUSED,
                    who.getName() + " tried to approve approval #" + id + " for agent '" + r.getAgentName()
                            + "', which they own; refused").actor(who.getName())));
            throw e;
        }
        audit.recordDurably(entry(request, AuditDecision.APPROVAL_GRANTED, "approval #" + id + " granted by "
                + who.getName() + noteSuffix(request) + "; the agent's next identical call goes through once")
                .actor(who.getName()));
        return ApprovalView.of(request);
    }

    @PostMapping("/{id}/deny")
    public ApprovalView deny(@PathVariable long id, @RequestBody(required = false) Decision decision,
                             Principal who) {
        ApprovalRequest request = approvals.deny(id, who.getName(), note(decision));
        audit.recordDurably(entry(request, AuditDecision.APPROVAL_DENIED, "approval #" + id + " denied by "
                + who.getName() + noteSuffix(request) + "; the same call stays blocked").actor(who.getName()));
        return ApprovalView.of(request);
    }

    private static AuditEntry entry(ApprovalRequest request, AuditDecision decision, String reason) {
        return AuditEntry.of(request.getUpstream(), decision, reason)
                .agent(request.getAgentSession()).agentName(request.getAgentName()).tool(request.getToolName());
    }

    private static String note(Decision decision) {
        return decision == null ? null : decision.note();
    }

    private static String noteSuffix(ApprovalRequest request) {
        return request.getNote() == null ? "" : " (\"" + request.getNote() + "\")";
    }

    private static ApprovalStatus parse(String status) {
        try {
            return ApprovalStatus.valueOf(status.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("status must be one of " + List.of(ApprovalStatus.values()));
        }
    }

    @ExceptionHandler(io.github.amansingh01.toolgate.approval.SelfApprovalException.class)
    ResponseEntity<Map<String, String>> selfApproval(io.github.amansingh01.toolgate.approval.SelfApprovalException e) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(NoSuchElementException.class)
    ResponseEntity<Map<String, String>> notFound(NoSuchElementException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(ApprovalConflictException.class)
    ResponseEntity<Map<String, String>> conflict(ApprovalConflictException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", e.getMessage()));
    }
}
