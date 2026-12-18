package io.github.amansingh01.toolgate.pinning;

public enum PinStatus {
    /** The pinned definition is approved and is what the upstream currently serves. */
    APPROVED,
    /** First seen while pinning requires approval. Hidden and blocked until an admin approves it. */
    PENDING_APPROVAL,
    /**
     * The upstream started serving a different definition after this tool was approved. The tool
     * stays hidden and blocked until an admin reviews the change, even if the server switches back,
     * because a server that flips its description is not one to trust silently.
     */
    CHANGED,
    /** An admin looked at this tool and said no. */
    REJECTED
}
