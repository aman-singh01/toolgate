package io.github.amansingh01.toolgate.accounts;

/** The change would break a rule about accounts, such as leaving no admin. */
public class AccountConflictException extends RuntimeException {

    public AccountConflictException(String message) {
        super(message);
    }
}
