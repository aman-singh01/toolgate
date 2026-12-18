package io.github.amansingh01.toolgate.secrets;

public enum SecretStatus {
    /** Swapped in at its destination, detected everywhere else. */
    ACTIVE,
    /** Never swapped in again. Its decoy stays a tripwire: any use of it is blocked and logged. */
    REVOKED
}
