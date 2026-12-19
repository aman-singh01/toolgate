package io.github.amansingh01.toolgate.admin;

import io.github.amansingh01.toolgate.agents.AgentAccount;
import io.github.amansingh01.toolgate.agents.AgentConflictException;
import io.github.amansingh01.toolgate.agents.AgentRules;
import io.github.amansingh01.toolgate.agents.AgentService;
import io.github.amansingh01.toolgate.agents.AgentService.Changes;
import io.github.amansingh01.toolgate.agents.AgentService.Issued;
import io.github.amansingh01.toolgate.audit.AuditDecision;
import io.github.amansingh01.toolgate.audit.AuditEntry;
import io.github.amansingh01.toolgate.audit.AuditService;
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
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Agents: one per agent that uses toolgate, each with an owner, a token and its own rules. Admins
 * manage them; viewers can read them. A token is returned once, when it is issued, and never again.
 */
@RestController
@RequestMapping("/admin/agents")
public class AgentAdminController {

    private final AgentService agents;
    private final AuditService audit;

    public AgentAdminController(AgentService agents, AuditService audit) {
        this.agents = agents;
        this.audit = audit;
    }

    /**
     * What an admin sends. {@code servers}, {@code tools} and {@code callsPerMinute} are the rules;
     * {@code token} (default true) says whether the agent gets a toolgate token, and
     * {@code oauthClientId} lets it sign in with an OAuth access token instead or as well.
     */
    public record AgentRequest(String name, String displayName, String owner, List<String> servers, List<String> tools,
                               Integer callsPerMinute, String oauthClientId, Boolean token) {

        AgentRules rules() {
            return servers == null && tools == null && callsPerMinute == null ? null
                    : new AgentRules(servers, tools, callsPerMinute);
        }
    }

    public record AgentView(String name, String displayName, String owner, List<String> servers, List<String> tools,
                            Integer callsPerMinute, String oauthClientId, boolean enabled, String tokenHint,
                            Instant tokenIssuedAt, Instant createdAt, String createdBy, Instant disabledAt,
                            String disabledBy, Instant lastUsedAt) {

        static AgentView of(AgentAccount a) {
            AgentRules rules = a.getRules();
            return new AgentView(a.getName(), a.getDisplayName(), a.getOwner(), rules.servers(), rules.tools(),
                    rules.callsPerMinute(), a.getOauthClientId(), a.isEnabled(), a.getTokenHint(), a.getTokenIssuedAt(),
                    a.getCreatedAt(), a.getCreatedBy(), a.getDisabledAt(), a.getDisabledBy(), a.getLastUsedAt());
        }
    }

    /** An agent and the token just issued for it. The only response that ever holds an agent token. */
    public record IssuedView(AgentView agent, String token) {

        static IssuedView of(Issued issued) {
            return new IssuedView(AgentView.of(issued.agent()), issued.token());
        }
    }

    @GetMapping
    public List<AgentView> list() {
        return agents.list().stream().map(AgentView::of).toList();
    }

    @GetMapping("/{name}")
    public AgentView get(@PathVariable String name) {
        return AgentView.of(agents.get(name));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public IssuedView create(@RequestBody AgentRequest request, Principal admin) {
        AgentRules rules = request.rules() == null ? new AgentRules(List.of(), List.of("*"), null) : request.rules();
        Issued issued = agents.create(request.name(), new Changes(request.displayName(), request.owner(), rules,
                request.oauthClientId()), request.token() == null || request.token(), admin.getName());
        AgentAccount a = issued.agent();
        record(AuditDecision.AGENT_CREATED, "agent '" + a.getName() + "' created by " + admin.getName() + ", owned by "
                + a.getOwner() + "; " + describe(a.getRules()), a.getName(), admin);
        return IssuedView.of(issued);
    }

    /**
     * Changes rules, owner or OAuth client id; anything left out stays as it is. Send
     * {@code "callsPerMinute": 0} to remove a call limit.
     */
    @PutMapping("/{name}")
    public AgentView change(@PathVariable String name, @RequestBody AgentRequest request, Principal admin) {
        AgentRules current = agents.get(name).getRules();
        AgentRules rules = request.rules() == null ? null : new AgentRules(
                request.servers() != null ? request.servers() : current.servers(),
                request.tools() != null ? request.tools() : current.tools(),
                request.callsPerMinute() == null ? current.callsPerMinute()
                        : request.callsPerMinute() == 0 ? null : request.callsPerMinute());
        AgentAccount a = agents.change(name, new Changes(request.displayName(), request.owner(), rules,
                request.oauthClientId()));
        record(AuditDecision.AGENT_CHANGED, "agent '" + a.getName() + "' changed by " + admin.getName() + ": owner "
                + a.getOwner() + "; " + describe(a.getRules()), a.getName(), admin);
        return AgentView.of(a);
    }

    @PostMapping("/{name}/disable")
    public AgentView disable(@PathVariable String name, Principal admin) {
        AgentAccount a = agents.disable(name, admin.getName());
        record(AuditDecision.AGENT_CHANGED, "agent '" + a.getName() + "' disabled by " + admin.getName()
                + "; it can no longer sign in", a.getName(), admin);
        return AgentView.of(a);
    }

    @PostMapping("/{name}/enable")
    public AgentView enable(@PathVariable String name, Principal admin) {
        AgentAccount a = agents.enable(name);
        record(AuditDecision.AGENT_CHANGED, "agent '" + a.getName() + "' enabled by " + admin.getName(), a.getName(), admin);
        return AgentView.of(a);
    }

    @PostMapping("/{name}/token")
    public IssuedView newToken(@PathVariable String name, Principal admin) {
        Issued issued = agents.newToken(name);
        record(AuditDecision.TOKEN_ISSUED, "new token for agent '" + issued.agent().getName() + "' issued by "
                + admin.getName() + "; the old one stopped working", issued.agent().getName(), admin);
        return IssuedView.of(issued);
    }

    static String describe(AgentRules rules) {
        return "servers " + rules.servers() + ", tools " + rules.tools() + ", "
                + (rules.callsPerMinute() == null ? "no call limit" : rules.callsPerMinute() + " calls a minute");
    }

    private void record(AuditDecision decision, String reason, String agent, Principal who) {
        audit.recordDurably(AuditEntry.of(AccountAdminController.AUDIT_UPSTREAM, decision, reason)
                .actor(who.getName()).agentName(agent));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(NoSuchElementException.class)
    ResponseEntity<Map<String, String>> notFound(NoSuchElementException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(AgentConflictException.class)
    ResponseEntity<Map<String, String>> conflict(AgentConflictException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", e.getMessage()));
    }
}
