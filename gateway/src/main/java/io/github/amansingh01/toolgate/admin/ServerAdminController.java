package io.github.amansingh01.toolgate.admin;

import io.github.amansingh01.toolgate.audit.AuditDecision;
import io.github.amansingh01.toolgate.audit.AuditEntry;
import io.github.amansingh01.toolgate.audit.AuditService;
import io.github.amansingh01.toolgate.pinning.ServerPin;
import io.github.amansingh01.toolgate.pinning.ServerPinService;
import java.security.Principal;
import java.time.Instant;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Server version pins: which version each pinned upstream is approved at, and approving an update. */
@RestController
@RequestMapping("/admin/servers")
public class ServerAdminController {

    private final ServerPinService serverPins;
    private final AuditService audit;

    public ServerAdminController(ServerPinService serverPins, AuditService audit) {
        this.serverPins = serverPins;
        this.audit = audit;
    }

    record ServerPinView(String upstream, String serverName, String approvedVersion, String reportedVersion,
                         boolean held, Instant firstSeenAt, Instant lastSeenAt, Instant decidedAt, String decidedBy) {

        static ServerPinView of(ServerPin pin) {
            return new ServerPinView(pin.getUpstream(), pin.getServerName(), pin.getApprovedVersion(),
                    pin.getReportedVersion(), pin.isHeld(), pin.getFirstSeenAt(), pin.getLastSeenAt(),
                    pin.getDecidedAt(), pin.getDecidedBy());
        }
    }

    record ApproveVersion(String version) {
    }

    @GetMapping
    public List<ServerPinView> servers() {
        return serverPins.all().stream().map(ServerPinView::of).toList();
    }

    /** Approves the version the server reports now. {@code version} must be that version: the one reviewed. */
    @PostMapping("/{upstream}/approve")
    public ServerPinView approve(@PathVariable String upstream, @RequestBody ApproveVersion request, Principal admin) {
        ServerPin pin = serverPins.approve(upstream, request.version(), admin.getName());
        audit.recordDurably(AuditEntry.of(upstream, AuditDecision.ADMIN_APPROVED,
                "approved server version " + pin.getApprovedVersion() + " by " + admin.getName()).actor(admin.getName()));
        return ServerPinView.of(pin);
    }
}
