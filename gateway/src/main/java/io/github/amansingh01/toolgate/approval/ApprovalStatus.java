package io.github.amansingh01.toolgate.approval;

public enum ApprovalStatus {
    /** Held, waiting for a person. */
    PENDING,
    /** Approved; the agent's next identical call goes through, once. */
    APPROVED,
    /** Denied; identical calls stay blocked until the approval window passes. */
    DENIED,
    /** Approved and used by the call it was for. */
    USED,
    /** Nobody decided, or nobody used the approval, in time. */
    EXPIRED
}
