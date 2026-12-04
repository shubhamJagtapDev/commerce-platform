package com.commerce.catalog.problem;

/** The request body is over the limit. Reported as 413 REQUEST_TOO_LARGE. */
public final class RequestTooLargeException extends CatalogProblemException {
    public RequestTooLargeException() {
        super(ProblemCode.REQUEST_TOO_LARGE, "The request body is too large");
    }
}
