package io.github.amansingh01.toolgate.approval;

/** A decision on a request that is no longer waiting: already decided, used or expired. */
public class ApprovalConflictException extends RuntimeException {

    public ApprovalConflictException(String message) {
        super(message);
    }
}
