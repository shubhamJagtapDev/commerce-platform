package com.commerce.identityaccess.auth.exceptions;

public final class BffLogoutUnavailableException extends RuntimeException {
    public BffLogoutUnavailableException() {
        super("BFF logout could not be confirmed");
    }

    public BffLogoutUnavailableException(Throwable cause) {
        super("BFF logout could not be confirmed", cause);
    }
}
