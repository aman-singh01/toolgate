package io.github.amansingh01.toolgate.approval;

/** Someone tried to approve a call made by an agent they own. */
public class SelfApprovalException extends RuntimeException {

    public SelfApprovalException(String message) {
        super(message);
    }
}
