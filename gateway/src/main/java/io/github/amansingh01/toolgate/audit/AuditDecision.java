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
    ADMIN_REJECTED
}
