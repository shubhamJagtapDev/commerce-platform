package com.commerce.catalog.problem;

import org.jspecify.annotations.Nullable;

/** The request is readable but a parameter or header breaks the contract. Reported as 400 INVALID_REQUEST. */
public final class InvalidRequestException extends CatalogProblemException {
    public InvalidRequestException(String message) {
        super(ProblemCode.INVALID_REQUEST, message);
    }

    public InvalidRequestException(String message, @Nullable Throwable cause) {
        super(ProblemCode.INVALID_REQUEST, message, cause);
    }
}
