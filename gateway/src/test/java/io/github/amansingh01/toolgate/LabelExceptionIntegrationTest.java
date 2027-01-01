package io.github.amansingh01.toolgate;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.amansingh01.toolgate.mcp.JsonRpc;
import io.github.amansingh01.toolgate.support.FakeMcpServer;
import io.github.amansingh01.toolgate.support.McpTestClient;
import io.github.amansingh01.toolgate.support.McpTestClient.Reply;
import io.github.amansingh01.toolgate.support.PostgresContainer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** STRICT mode with one repository listed as public, read from configuration and applied to real calls. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class LabelExceptionIntegrationTest {

    static final ObjectMapper MAPPER = new ObjectMapper();
    static final FakeMcpServer GITHUB = new FakeMcpServer()
            .tool("list_issues", "List issues.").tool("get_file_contents", "Read a file.")
            .tool("create_pull_request", "Open a pull request.")
            .replyWith("list_issues", "The README says recieve instead of receive.")
            .replyWith("get_file_contents", "The contents of the file that was asked for.");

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
        registry.add("toolgate.policy.rule-of-two", () -> "STRICT");
        registry.add("toolgate.upstreams.github.url", GITHUB::url);
        ProvenanceIntegrationTest.label(registry, 0, "github", "list_issues", "UNTRUSTED");
        ProvenanceIntegrationTest.label(registry, 1, "github", "get_file_contents", "PRIVATE");
        registry.add("toolgate.policy.labels[1].unless[0].argument", () -> "repo");
        registry.add("toolgate.policy.labels[1].unless[0].values[0]", () -> "acme/website");
        registry.add("toolgate.policy.labels[1].unless[1].argument", () -> "path");
        ProvenanceIntegrationTest.label(registry, 2, "github", "create_pull_request", "EXTERNAL");
    }

    @AfterAll
    static void stop() {
        GITHUB.close();
    }

    @LocalServerPort
    int port;

    McpTestClient agent;
    String session;

    @BeforeEach
    void anAgentThatHasReadAPublicIssue() {
        agent = new McpTestClient(port);
        session = agent.initialize("github");
        agent.listTools("github", session);
        assertThat(call("list_issues", args("repo", "acme/website")).error().isMissingNode()).isTrue();
    }

    @Test
    void fixingATypoInAPublicRepositoryNeedsNobody() {
        call("get_file_contents", args("repo", "acme/website", "path", "README.md"));
        assertThat(openPullRequest().error().isMissingNode()).isTrue();
    }

    @Test
    void aPrivateRepositoryIsStillHeld() {
        call("get_file_contents", args("repo", "acme/payroll", "path", "salaries.csv"));
        assertHeld(openPullRequest());
    }

    @Test
    void readingThePublicOneFirstDoesNotHideThePrivateOne() {
        call("get_file_contents", args("repo", "acme/website", "path", "README.md"));
        call("get_file_contents", args("repo", "acme/payroll", "path", "salaries.csv"));
        assertHeld(openPullRequest());
    }

    @Test
    void aPathThatClimbsOutOfThePublicRepositoryIsStillHeld() {
        call("get_file_contents", args("repo", "acme/website", "path", "../payroll/salaries.csv"));
        assertHeld(openPullRequest());
    }

    @Test
    void anExtraArgumentIsStillHeld() {
        call("get_file_contents", args("repo", "acme/website", "path", "salaries.csv", "repository", "acme/payroll"));
        assertHeld(openPullRequest());
    }

    private Reply openPullRequest() {
        return call("create_pull_request", args("repo", "acme/website", "title", "Typo", "body", "recieve -> receive"));
    }

    private Reply call(String tool, ObjectNode arguments) {
        return agent.call("github", session, tool, arguments);
    }

    private static void assertHeld(Reply reply) {
        assertThat(reply.error().path("code").asInt()).as(reply.body().toString()).isEqualTo(JsonRpc.BLOCKED_BY_POLICY);
        assertThat(reply.error().path("message").asText()).contains("Rule of Two");
    }

    private static ObjectNode args(String... pairs) {
        ObjectNode node = MAPPER.createObjectNode();
        for (int i = 0; i < pairs.length; i += 2) {
            node.put(pairs[i], pairs[i + 1]);
        }
        return node;
    }
}
