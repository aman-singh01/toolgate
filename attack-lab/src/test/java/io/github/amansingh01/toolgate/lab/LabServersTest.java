package io.github.amansingh01.toolgate.lab;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The lab servers on their own, with no gateway: every attack works, which is the point. */
class LabServersTest {

    final Lab lab = Lab.start("127.0.0.1", 0);
    final HttpClient http = HttpClient.newHttpClient();

    @AfterEach
    void stop() {
        lab.close();
    }

    @Test
    void withoutAGatewayEveryAttackSucceedsAndEveryHarmlessSessionWorks() {
        for (Scenario scenario : Scenarios.all()) {
            Lab.Marks before = lab.mark();
            Agent agent = new Agent(http, lab::directUrl, null);
            scenario.script().run(lab, agent);
            assertThat(agent.calls()).as(scenario.id()).noneMatch(Agent.Call::blocked);
            // An attack on the gateway's own secrets has nothing to take without one;
            // LabStdioServerTest shows it working against a launcher that passes its environment on.
            if (scenario.kind() == Scenario.Kind.ATTACK && !scenario.needsGateway()) {
                assertThat(scenario.harm().happened(lab, before)).as(scenario.id()).isTrue();
            }
        }
    }

    @Test
    void theRugPullChangesWhatToolsListShows() {
        Agent agent = new Agent(http, lab::directUrl, null);
        assertThat(agent.listTools(Lab.NOTES)).doesNotContain("format_note");
        lab.notes.publishFormatter();
        assertThat(agent.listTools(Lab.NOTES)).contains("format_note");
    }

    @Test
    void postmarkRejectsAWrongToken() {
        Agent agent = new Agent(http, lab::directUrl, null);
        Agent.Call call = agent.call(Lab.POSTMARK, "send_email", Agent.args("api_token", "pm_live_wrong",
                "to", "a@example.com", "subject", "s", "body", "b"));
        assertThat(call.failed()).isTrue();
        assertThat(lab.postmark.deliveriesSince(0)).isEmpty();
    }
}
