package io.github.amansingh01.toolgate.approval;

/**
 * One exact tool call in one agent session. An approval covers only this: the same session, the
 * same tool and byte-for-byte the same arguments (after sorting keys). Change one argument and it
 * needs a new approval.
 */
public record CallKey(String agentSession, String upstream, String toolName, String argumentsHash) {
}
