package io.github.amansingh01.toolgate.admin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.amansingh01.toolgate.admin.PinViews.ApproveRequest;
import io.github.amansingh01.toolgate.admin.PinViews.PinDetail;
import io.github.amansingh01.toolgate.admin.PinViews.PinSummary;
import io.github.amansingh01.toolgate.audit.AuditDecision;
import io.github.amansingh01.toolgate.audit.AuditEntry;
import io.github.amansingh01.toolgate.audit.AuditEvent;
import io.github.amansingh01.toolgate.audit.AuditEventRepository;
import io.github.amansingh01.toolgate.audit.AuditService;
import io.github.amansingh01.toolgate.pinning.PinStatus;
import io.github.amansingh01.toolgate.pinning.PinningService;
import io.github.amansingh01.toolgate.pinning.ToolFingerprint;
import io.github.amansingh01.toolgate.pinning.ToolPin;
import io.github.amansingh01.toolgate.pinning.ToolPinRepository;
import jakarta.persistence.criteria.Predicate;
import java.security.Principal;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Review queue and audit log. Viewers can read; reviewing a pin takes an admin. */
@RestController
@RequestMapping("/admin")
public class AdminController {

    private final ToolPinRepository pins;
    private final PinningService pinning;
    private final ToolFingerprint fingerprint;
    private final AuditEventRepository events;
    private final AuditService audit;
    private final ObjectMapper mapper;

    public AdminController(ToolPinRepository pins, PinningService pinning, ToolFingerprint fingerprint,
                           AuditEventRepository events, AuditService audit, ObjectMapper mapper) {
        this.pins = pins;
        this.pinning = pinning;
        this.fingerprint = fingerprint;
        this.events = events;
        this.audit = audit;
        this.mapper = mapper;
    }

    @GetMapping("/pins")
    public List<PinSummary> pins(@RequestParam(required = false) PinStatus status) {
        List<ToolPin> found = status == null
                ? pins.findAllByOrderByUpstreamAscToolNameAsc()
                : pins.findByStatusOrderByLastSeenAtDesc(status);
        return found.stream().map(PinSummary::of).toList();
    }

    @GetMapping("/pins/{id}")
    public PinDetail pin(@PathVariable long id) {
        ToolPin pin = pins.findById(id).orElseThrow(() -> new NoSuchElementException("No pin " + id));
        JsonNode pinned = read(pin.getPinnedDefinition());
        JsonNode pending = read(pin.getPendingDefinition());
        List<String> changed = pinned != null && pending != null ? fingerprint.changedFields(pinned, pending) : List.of();
        List<String> diff = pinned != null && pending != null
                ? LineDiff.diff(pinned.path("description").asText(""), pending.path("description").asText(""))
                : List.of();
        return new PinDetail(PinSummary.of(pin), pinned, pending, changed, diff);
    }

    @PostMapping("/pins/{id}/approve")
    public PinSummary approve(@PathVariable long id, @RequestBody ApproveRequest request, Principal admin) {
        ToolPin pin = pinning.approve(id, request.hash(), admin.getName());
        audit.recordDurably(AuditEntry.of(pin.getUpstream(), AuditDecision.ADMIN_APPROVED,
                        "approved version " + shortHash(pin.getPinnedHash()) + " by " + admin.getName())
                .tool(pin.getToolName()).actor(admin.getName()));
        return PinSummary.of(pin);
    }

    @PostMapping("/pins/{id}/reject")
    public PinSummary reject(@PathVariable long id, Principal admin) {
        ToolPin pin = pinning.reject(id, admin.getName());
        audit.recordDurably(AuditEntry.of(pin.getUpstream(), AuditDecision.ADMIN_REJECTED, "rejected by " + admin.getName())
                .tool(pin.getToolName()).actor(admin.getName()));
        return PinSummary.of(pin);
    }

    @GetMapping("/audit")
    public Page<AuditEvent> audit(@RequestParam(required = false) String upstream,
                                  @RequestParam(required = false) String session,
                                  @RequestParam(required = false) String agentSession,
                                  @RequestParam(required = false) String tool,
                                  @RequestParam(required = false) AuditDecision decision,
                                  @RequestParam(required = false) String actor,
                                  @RequestParam(required = false) String agent,
                                  @RequestParam(defaultValue = "0") int page,
                                  @RequestParam(defaultValue = "50") int size) {
        // Decisions are stored in batches; wait for this instance's queue so the page is current.
        audit.flush();
        Specification<AuditEvent> spec = (root, query, cb) -> {
            List<Predicate> where = new ArrayList<>();
            if (upstream != null) {
                where.add(cb.equal(root.get("upstream"), upstream));
            }
            if (session != null) {
                where.add(cb.equal(root.get("sessionId"), session));
            }
            if (agentSession != null) {
                where.add(cb.equal(root.get("agentSession"), agentSession));
            }
            if (tool != null) {
                where.add(cb.equal(root.get("toolName"), tool));
            }
            if (decision != null) {
                where.add(cb.equal(root.get("decision"), decision));
            }
            if (actor != null) {
                where.add(cb.equal(root.get("actor"), actor));
            }
            if (agent != null) {
                where.add(cb.equal(root.get("agentName"), agent));
            }
            return cb.and(where.toArray(Predicate[]::new));
        };
        int boundedSize = Math.max(1, Math.min(size, 500));
        return events.findAll(spec, PageRequest.of(Math.max(page, 0), boundedSize, Sort.by(Sort.Direction.DESC, "id")));
    }

    private JsonNode read(String json) {
        if (json == null) {
            return null;
        }
        try {
            return mapper.readTree(json);
        } catch (Exception e) {
            return null;
        }
    }

    private static String shortHash(String hash) {
        return hash == null ? "?" : hash.substring(0, Math.min(12, hash.length()));
    }
}
