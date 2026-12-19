package io.github.amansingh01.toolgate.admin;

import io.github.amansingh01.toolgate.accounts.Account;
import io.github.amansingh01.toolgate.accounts.AccountConflictException;
import io.github.amansingh01.toolgate.accounts.AccountService;
import io.github.amansingh01.toolgate.accounts.AccountService.Issued;
import io.github.amansingh01.toolgate.accounts.Role;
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
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Accounts: one per person, each with a role and a token. Admins manage them under
 * {@code /admin/accounts}; anyone signed in can see their own account and issue themselves a new
 * token under {@code /admin/me}. A token is returned once, when it is issued, and never again.
 */
@RestController
@RequestMapping("/admin")
public class AccountAdminController {

    /** Audit rows need an upstream; account changes belong to toolgate itself. */
    static final String AUDIT_UPSTREAM = "toolgate";

    private final AccountService accounts;
    private final AuditService audit;

    public AccountAdminController(AccountService accounts, AuditService audit) {
        this.accounts = accounts;
        this.audit = audit;
    }

    public record CreateRequest(String username, String displayName, String role) {
    }

    public record RoleRequest(String role) {
    }

    public record AccountView(String username, String displayName, Role role, boolean enabled, String tokenHint,
                              Instant tokenIssuedAt, Instant createdAt, String createdBy, Instant disabledAt,
                              String disabledBy, Instant lastUsedAt) {

        static AccountView of(Account a) {
            return new AccountView(a.getUsername(), a.getDisplayName(), a.getRole(), a.isEnabled(), a.getTokenHint(),
                    a.getTokenIssuedAt(), a.getCreatedAt(), a.getCreatedBy(), a.getDisabledAt(), a.getDisabledBy(),
                    a.getLastUsedAt());
        }
    }

    /** An account and the token just issued for it. The only response that ever holds a token. */
    public record IssuedView(AccountView account, String token) {

        static IssuedView of(Issued issued) {
            return new IssuedView(AccountView.of(issued.account()), issued.token());
        }
    }

    @GetMapping("/accounts")
    public List<AccountView> list() {
        return accounts.list().stream().map(AccountView::of).toList();
    }

    @GetMapping("/accounts/{username}")
    public AccountView get(@PathVariable String username) {
        return AccountView.of(accounts.get(username));
    }

    @PostMapping("/accounts")
    @ResponseStatus(HttpStatus.CREATED)
    public IssuedView create(@RequestBody CreateRequest request, Principal admin) {
        Issued issued = accounts.create(request.username(), request.displayName(), role(request.role()), admin.getName());
        record(AuditDecision.ACCOUNT_CREATED, "account '" + issued.account().getUsername() + "' created as "
                + issued.account().getRole() + " by " + admin.getName(), admin);
        return IssuedView.of(issued);
    }

    @PostMapping("/accounts/{username}/disable")
    public AccountView disable(@PathVariable String username, Principal admin) {
        Account account = accounts.disable(username, admin.getName());
        record(AuditDecision.ACCOUNT_CHANGED, "account '" + account.getUsername() + "' disabled by " + admin.getName()
                + "; its token stopped working", admin);
        return AccountView.of(account);
    }

    @PostMapping("/accounts/{username}/enable")
    public AccountView enable(@PathVariable String username, Principal admin) {
        Account account = accounts.enable(username);
        record(AuditDecision.ACCOUNT_CHANGED, "account '" + account.getUsername() + "' enabled by " + admin.getName(), admin);
        return AccountView.of(account);
    }

    @PostMapping("/accounts/{username}/role")
    public AccountView changeRole(@PathVariable String username, @RequestBody RoleRequest request, Principal admin) {
        Account account = accounts.changeRole(username, role(request.role()));
        record(AuditDecision.ACCOUNT_CHANGED, "account '" + account.getUsername() + "' is now " + account.getRole()
                + ", changed by " + admin.getName(), admin);
        return AccountView.of(account);
    }

    @PostMapping("/accounts/{username}/token")
    public IssuedView newToken(@PathVariable String username, Principal admin) {
        Issued issued = accounts.newToken(username);
        record(AuditDecision.TOKEN_ISSUED, "new token for '" + issued.account().getUsername() + "' issued by "
                + admin.getName() + "; the old one stopped working", admin);
        return IssuedView.of(issued);
    }

    @GetMapping("/me")
    public AccountView me(Principal me) {
        return AccountView.of(accounts.get(me.getName()));
    }

    @PostMapping("/me/token")
    public IssuedView newOwnToken(Principal me) {
        Issued issued = accounts.newToken(me.getName());
        record(AuditDecision.TOKEN_ISSUED, "'" + me.getName() + "' issued themselves a new token; the old one stopped working", me);
        return IssuedView.of(issued);
    }

    private void record(AuditDecision decision, String reason, Principal who) {
        audit.recordDurably(AuditEntry.of(AUDIT_UPSTREAM, decision, reason).actor(who.getName()));
    }

    private static Role role(String role) {
        if (role == null || role.isBlank()) {
            throw new IllegalArgumentException("role must be one of " + List.of(Role.values()));
        }
        try {
            return Role.valueOf(role.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("role must be one of " + List.of(Role.values()));
        }
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(NoSuchElementException.class)
    ResponseEntity<Map<String, String>> notFound(NoSuchElementException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(AccountConflictException.class)
    ResponseEntity<Map<String, String>> conflict(AccountConflictException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", e.getMessage()));
    }
}
