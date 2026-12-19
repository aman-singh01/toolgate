package io.github.amansingh01.toolgate.agents;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

class AgentRulesTest {

    @Test
    void serversAndToolPatternsDecideWhatAnAgentMayUse() {
        AgentRules rules = new AgentRules(List.of("github", "notes"), List.of("github/list_*", "notes/*"), 10);
        assertThat(rules.allowsServer("github")).isTrue();
        assertThat(rules.allowsServer("mailer")).isFalse();
        assertThat(rules.allowsTool("github", "list_issues")).isTrue();
        assertThat(rules.allowsTool("github", "create_pull_request")).isFalse();
        assertThat(rules.allowsTool("notes", "anything")).isTrue();
        assertThat(rules.allowsTool("mailer", "send_email")).as("a tool on a server it may not reach").isFalse();
    }

    @Test
    void aStarMatchesAnyRunOfCharacters() {
        assertThat(AgentRules.glob("*/search_*", "notes/search_notes")).isTrue();
        assertThat(AgentRules.glob("*/search_*", "notes/read_note")).isFalse();
        assertThat(AgentRules.glob("notes/read_note", "notes/read_note")).isTrue();
        assertThat(AgentRules.glob("notes/read_note", "notes/read_notes")).isFalse();
        assertThat(AgentRules.glob("a*b*c", "aXXbYYc")).isTrue();
        assertThat(AgentRules.glob("a*b*c", "aXXbYY")).isFalse();
        assertThat(new AgentRules(List.of("*"), null, null).allowsTool("any", "tool")).isTrue();
    }

    @Test
    void nothingIsAllowedUnlessListed() {
        AgentRules none = new AgentRules(List.of(), List.of("*"), null);
        assertThat(none.allowsServer("notes")).isFalse();
        assertThat(none.allowsTool("notes", "search_notes")).isFalse();
    }

    @Test
    void badRulesAreRefused() {
        assertThatThrownBy(() -> new AgentRules(List.of("no spaces"), null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AgentRules(List.of("*"), List.of("toolwithoutserver"), null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AgentRules(List.of("*"), null, 0)).isInstanceOf(IllegalArgumentException.class);
    }
}
