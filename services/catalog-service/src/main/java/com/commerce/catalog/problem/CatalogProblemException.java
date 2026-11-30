package com.commerce.catalog.problem;

import org.jspecify.annotations.Nullable;

/**
 * Base of every expected failure that Catalog reports to a client as a problem response. One handler in
 * {@code GlobalProblemHandler} maps it, so a new failure needs no new handler. The message is for logs only. It must
 * not contain rejected values, tokens, or keys.
 */
public abstract class CatalogProblemException extends RuntimeException {
    private final ProblemCode code;

    protected CatalogProblemException(ProblemCode code, String message) {
        super(message);
        this.code = code;
    }

    protected CatalogProblemException(ProblemCode code, String message, @Nullable Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public ProblemCode code() {
        return code;
    }
}
