package io.github.amansingh01.toolgate;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.amansingh01.toolgate.audit.AuditDecision;
import io.github.amansingh01.toolgate.audit.AuditEventRepository;
import io.github.amansingh01.toolgate.audit.AuditService;
import io.github.amansingh01.toolgate.support.FakeMcpServer;
import io.github.amansingh01.toolgate.support.McpTestClient;
import io.github.amansingh01.toolgate.support.McpTestClient.Reply;
import io.github.amansingh01.toolgate.support.PostgresContainer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** MONITOR mode logs what STRICT would hold and lets it through, for a trial run on real traffic. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class MonitorModeTest {

    static final ObjectMapper MAPPER = new ObjectMapper();
    static final FakeMcpServer GITHUB = new FakeMcpServer()
            .tool("list_issues", "List issues.").tool("get_file_contents", "Read a file.")
            .tool("create_pull_request", "Open a pull request.");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        var postgres = PostgresContainer.INSTANCE;
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("toolgate.auth.bootstrap-token", () -> PostgresContainer.TEST_ADMIN_TOKEN);
        registry.add("toolgate.agents.bootstrap-token", () -> PostgresContainer.TEST_AGENT_TOKEN);
        registry.add("toolgate.agents.bootstrap-owner", () -> PostgresContainer.TEST_AGENT_OWNER);
        registry.add("toolgate.secrets.master-key", () -> PostgresContainer.TEST_MASTER_KEY);
        registry.add("toolgate.policy.rule-of-two", () -> "MONITOR");
        registry.add("toolgate.upstreams.github.url", GITHUB::url);
        ProvenanceIntegrationTest.label(registry, 0, "github", "list_issues", "UNTRUSTED");
        ProvenanceIntegrationTest.label(registry, 1, "github", "get_file_contents", "PRIVATE");
        ProvenanceIntegrationTest.label(registry, 2, "github", "create_pull_request", "EXTERNAL");
    }

    @AfterAll
    static void stop() {
        GITHUB.close();
    }

    @LocalServerPort
    int port;

    @Autowired
    AuditEventRepository auditEvents;

    @Autowired
    AuditService auditService;

    /** Decisions are stored in batches; wait for them before reading the table. */
    AuditEventRepository audit() {
        auditService.flush();
        return auditEvents;
    }

    @Test
    void letsTheCallThroughAndLogsWhatWouldHaveBeenHeld() {
        McpTestClient agent = new McpTestClient(port);
        String session = agent.initialize("github");
        agent.listTools("github", session);
        agent.call("github", session, "list_issues", MAPPER.createObjectNode().put("repo", "acme/website"));
        agent.call("github", session, "get_file_contents", MAPPER.createObjectNode().put("repo", "acme/payroll"));
        Reply reply = agent.call("github", session, "create_pull_request", MAPPER.createObjectNode().put("body", "x"));

        assertThat(reply.error().isMissingNode()).isTrue();
        assertThat(GITHUB.callsTo("create_pull_request")).isEqualTo(1);
        assertThat(audit().findAll()).anySatisfy(e -> {
            assertThat(e.getDecision()).isEqualTo(AuditDecision.RULE_OF_TWO_WOULD_HOLD);
            assertThat(e.getReason()).startsWith("monitor mode, let through: this session already read untrusted content");
        });
    }
}
