package io.github.amansingh01.toolgate.agents;

/**
 * A signed-in agent, as the rest of toolgate sees it during one request.
 *
 * @param name   the agent's name, unique in toolgate
 * @param owner  the username of the person responsible for it
 * @param rules  what it may do
 * @param signIn how it signed in: {@code token} (a toolgate agent token) or {@code oauth} (an
 *               access token from the configured authorization server)
 */
public record AgentPrincipal(String name, String owner, AgentRules rules, String signIn) {

    @Override
    public String toString() {
        return name;
    }
}
