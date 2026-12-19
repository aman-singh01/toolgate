package io.github.amansingh01.toolgate;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.amansingh01.toolgate.pinning.PinStatus;
import io.github.amansingh01.toolgate.pinning.PinningService;
import io.github.amansingh01.toolgate.pinning.ToolPin;
import io.github.amansingh01.toolgate.pinning.ToolPinRepository;
import io.github.amansingh01.toolgate.support.FakeMcpServer;
import io.github.amansingh01.toolgate.support.McpTestClient;
import io.github.amansingh01.toolgate.support.PostgresContainer;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RequireApprovalModeTest {

    static final FakeMcpServer STRICT = new FakeMcpServer();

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
        registry.add("toolgate.pinning.mode", () -> "REQUIRE_APPROVAL");
        registry.add("toolgate.upstreams.strict.url", STRICT::url);
    }

    @AfterAll
    static void stop() {
        STRICT.close();
    }

    @LocalServerPort
    int port;

    @Autowired
    ToolPinRepository pins;

    @Autowired
    PinningService pinning;

    @Test
    void hidesNewToolsUntilApproved() {
        McpTestClient agent = new McpTestClient(port);
        String session = agent.initialize("strict");

        assertThat(agent.listTools("strict", session).result().path("tools")).isEmpty();
        assertThat(agent.callTool("strict", session, "read_note", "1").error().path("data").path("outcome").asText())
                .isEqualTo("PENDING_APPROVAL");
        assertThat(STRICT.callsTo("read_note")).isZero();

        ToolPin pin = pins.findByUpstreamAndToolName("strict", "read_note").orElseThrow();
        assertThat(pin.getStatus()).isEqualTo(PinStatus.PENDING_APPROVAL);
        pinning.approve(pin.getId(), pin.getPendingHash(), "reviewer");

        var names = StreamSupport.stream(agent.listTools("strict", session).result().path("tools").spliterator(), false)
                .map(t -> t.path("name").asText()).toList();
        assertThat(names).containsExactly("read_note");
        assertThat(agent.callTool("strict", session, "read_note", "1").error().isMissingNode()).isTrue();
        assertThat(STRICT.callsTo("read_note")).isEqualTo(1);
    }
}
