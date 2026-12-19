package io.github.amansingh01.toolgate.agents;

import io.github.amansingh01.toolgate.provenance.SessionStore;
import java.time.Duration;
import org.springframework.stereotype.Component;

/**
 * Each agent's tool calls per minute. Counted in the session store, so with Redis every toolgate
 * instance shares one count per agent; in memory each instance counts on its own.
 */
@Component
public class CallLimiter {

    static final Duration WINDOW = Duration.ofMinutes(1);

    private final SessionStore store;

    public CallLimiter(SessionStore store) {
        this.store = store;
    }

    /** Counts this call; true if it is within the agent's limit (always, when it has none). */
    public boolean allow(AgentPrincipal agent) {
        Integer limit = agent.rules().callsPerMinute();
        if (limit == null) {
            return true;
        }
        return store.countInWindow("agent-calls:" + agent.name(), WINDOW) <= limit;
    }
}
