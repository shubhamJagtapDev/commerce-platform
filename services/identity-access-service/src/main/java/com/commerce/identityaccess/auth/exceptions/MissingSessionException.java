package com.commerce.identityaccess.auth.exceptions;

public final class MissingSessionException extends RuntimeException {
    private final boolean logoutRetryAvailable;

    public MissingSessionException() {
        this(false);
    }

    private MissingSessionException(boolean logoutRetryAvailable) {
        super("An active session is required");
        this.logoutRetryAvailable = logoutRetryAvailable;
    }

    public static MissingSessionException revokedSession() {
        return new MissingSessionException(true);
    }

    public boolean logoutRetryAvailable() {
        return logoutRetryAvailable;
    }
}
