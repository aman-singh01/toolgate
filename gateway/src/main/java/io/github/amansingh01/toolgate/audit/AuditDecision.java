package io.github.amansingh01.toolgate.audit;

public enum AuditDecision {
    /** A message relayed without inspection (initialize, ping, notifications, other methods). */
    FORWARDED,
    /** A tools/list reply relayed, possibly with some tools removed. */
    TOOLS_LISTED,
    /** A tool seen for the first time and pinned. */
    TOOL_PINNED,
    /** A new tool held back until an admin approves it. */
    TOOL_PENDING,
    /** A new tool that looked poisoned, held for review instead of being pinned on trust. */
    TOOL_QUARANTINED,
    /** A tool whose definition changed after approval (a possible rug pull). */
    TOOL_CHANGED,
    /** A tools/call allowed through. */
    CALL_ALLOWED,
    /** A tools/call refused by policy. */
    CALL_BLOCKED,
    /** The upstream failed or sent something toolgate could not use. */
    UPSTREAM_ERROR,
    /** An admin approved a tool version. */
    ADMIN_APPROVED,
    /** An admin rejected a tool. */
    ADMIN_REJECTED,
    /** A message blocked because it carried a decoy outside the one place it may be used. */
    LEAK_BLOCKED,
    /** A real secret found in an upstream reply and replaced with its decoy before the agent saw it. */
    SECRET_REDACTED,
    /** An admin stored a new secret. */
    SECRET_STORED,
    /** An admin revoked a secret; its decoy stays a tripwire. */
    SECRET_REVOKED,
    /** A call held by the Rule of Two until a person approves it, or still denied. */
    RULE_OF_TWO_HELD,
    /** Monitor mode: a call the Rule of Two would have held, let through. */
    RULE_OF_TWO_WOULD_HOLD,
    /** A person approved a held call. */
    APPROVAL_GRANTED,
    /** A person denied a held call. */
    APPROVAL_DENIED,
    /** An admin created an account. */
    ACCOUNT_CREATED,
    /** An admin changed an account: disabled, enabled, or a new role. */
    ACCOUNT_CHANGED,
    /** A new token was issued for an account or an agent; the old one stopped working. */
    TOKEN_ISSUED,
    /** An agent's request refused by its rules: a server or tool it may not use, its call limit, or someone else's session. */
    AGENT_REFUSED,
    /** An admin created an agent. */
    AGENT_CREATED,
    /** An admin changed an agent: its rules, owner or OAuth client, or disabled or enabled it. */
    AGENT_CHANGED,
    /** Someone tried to approve a call made by an agent they own. */
    SELF_APPROVAL_REFUSED,
    /** An admin moved the stored secrets to the key provider's newest key. */
    SECRET_KEYS_ROTATED,
    /** A server pinned to its version reported a version nobody approved; its tools are held. */
    SERVER_VERSION_CHANGED,
    /** A server pinned to its version reported the approved version again; its tools are usable. */
    SERVER_VERSION_RESTORED
}
