package io.github.amansingh01.toolgate.admin;

import io.github.amansingh01.toolgate.audit.AuditDecision;
import io.github.amansingh01.toolgate.audit.AuditEntry;
import io.github.amansingh01.toolgate.audit.AuditService;
import io.github.amansingh01.toolgate.secrets.SecretConflictException;
import io.github.amansingh01.toolgate.secrets.SecretStatus;
import io.github.amansingh01.toolgate.secrets.SecretVault;
import io.github.amansingh01.toolgate.secrets.StoredSecret;
import java.security.Principal;
import java.time.Instant;
import java.util.List;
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
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Stores real credentials and hands back the decoy to give the agent. The real value goes in once
 * and is never returned by any endpoint.
 */
@RestController
@RequestMapping("/admin/secrets")
public class SecretAdminController {

    private final SecretVault vault;
    private final AuditService audit;

    public SecretAdminController(SecretVault vault, AuditService audit) {
        this.vault = vault;
        this.audit = audit;
    }

    /** {@code tools} is optional: leave it out to allow any tool on that upstream. */
    public record StoreRequest(String name, String value, String upstream, List<String> tools) {

        @Override
        public String toString() {
            return "StoreRequest[name=" + name + ", upstream=" + upstream + ", tools=" + tools + ", value=<hidden>]";
        }
    }

    public record SecretView(String name, String upstream, List<String> tools, String decoy, SecretStatus status,
                             Instant createdAt, String createdBy, Instant revokedAt, String revokedBy) {

        static SecretView of(StoredSecret secret) {
            return new SecretView(secret.getName(), secret.getUpstream(), secret.getAllowedTools(), secret.getDecoy(),
                    secret.getStatus(), secret.getCreatedAt(), secret.getCreatedBy(), secret.getRevokedAt(),
                    secret.getRevokedBy());
        }
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public SecretView store(@RequestBody StoreRequest request, Principal admin) {
        StoredSecret secret = vault.store(request.name(), request.value(), request.upstream(), request.tools(),
                admin.getName());
        String where = secret.getAllowedTools().isEmpty() ? "any tool on " + secret.getUpstream()
                : String.join(", ", secret.getAllowedTools()) + " on " + secret.getUpstream();
        audit.recordDurably(AuditEntry.of(secret.getUpstream(), AuditDecision.SECRET_STORED,
                "secret '" + secret.getName() + "' stored by " + admin.getName() + "; usable only by " + where)
                .actor(admin.getName()));
        return SecretView.of(secret);
    }

    @GetMapping
    public List<SecretView> list() {
        return vault.list().stream().map(SecretView::of).toList();
    }

    /** Which keys protect the stored secrets, and how many still need moving to the newest one. */
    @GetMapping("/keys")
    public SecretVault.KeyStatus keys() {
        return vault.keyStatus();
    }

    /**
     * Re-wraps every secret's data key with the key provider's newest key. Run it after rotating
     * the master key (or the Vault key); values and decoys don't change and calls keep working.
     */
    @PostMapping("/rotate")
    public SecretVault.Rotation rotate(Principal admin) {
        SecretVault.Rotation rotation = vault.rotate();
        audit.recordDurably(AuditEntry.of(AccountAdminController.AUDIT_UPSTREAM, AuditDecision.SECRET_KEYS_ROTATED,
                "secrets moved to " + rotation.currentKey() + " by " + admin.getName() + ": " + rotation.rewrapped()
                        + " re-wrapped, " + rotation.upgraded() + " from before v0.4, " + rotation.alreadyCurrent()
                        + " already current" + (rotation.failed().isEmpty() ? "" : ", failed: " + rotation.failed()))
                .actor(admin.getName()));
        return rotation;
    }

    @PostMapping("/{name}/revoke")
    public SecretView revoke(@PathVariable String name, Principal admin) {
        StoredSecret secret = vault.revoke(name, admin.getName());
        audit.recordDurably(AuditEntry.of(secret.getUpstream(), AuditDecision.SECRET_REVOKED,
                "secret '" + secret.getName() + "' revoked by " + admin.getName() + "; its decoy is now a tripwire")
                .actor(admin.getName()));
        return SecretView.of(secret);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(NoSuchElementException.class)
    ResponseEntity<Map<String, String>> notFound(NoSuchElementException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(SecretConflictException.class)
    ResponseEntity<Map<String, String>> conflict(SecretConflictException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", e.getMessage()));
    }
}
