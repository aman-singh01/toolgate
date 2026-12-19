package io.github.amansingh01.toolgate.agents;

import io.github.amansingh01.toolgate.config.ToolgateProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/** Creates the bootstrap agent on a fresh database, after the bootstrap admin who owns it. */
@Component
@Order(10)
class AgentBootstrap implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AgentBootstrap.class);

    private final AgentService agents;
    private final ToolgateProperties properties;

    AgentBootstrap(AgentService agents, ToolgateProperties properties) {
        this.agents = agents;
        this.properties = properties;
    }

    @Override
    public void run(ApplicationArguments args) {
        var config = properties.agents();
        if (config.bootstrapToken() != null
                && agents.bootstrap(config.bootstrapName(),
                        config.bootstrapOwner() != null ? config.bootstrapOwner() : properties.auth().bootstrapUsername(),
                        config.bootstrapToken())) {
            log.info("created the bootstrap agent '{}', which may use every server and tool; create an agent with its "
                    + "own rules for each real agent (POST /admin/agents) and remove TOOLGATE_AGENT_BOOTSTRAP_TOKEN",
                    config.bootstrapName());
        }
        if (!config.requireSignIn()) {
            log.warn("toolgate.agents.require-sign-in is false: anyone who can reach /mcp can use every server "
                    + "behind it, and per-agent rules do not apply");
        }
    }
}
