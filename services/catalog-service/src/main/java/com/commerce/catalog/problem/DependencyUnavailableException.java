package com.commerce.catalog.problem;

/**
 * The database did not answer in time. The result of a change can be unknown: the client retries with the same key.
 * Reported as 503 DEPENDENCY_UNAVAILABLE.
 */
public final class DependencyUnavailableException extends CatalogProblemException {
    public DependencyUnavailableException(Throwable cause) {
        super(ProblemCode.DEPENDENCY_UNAVAILABLE, "The Catalog database is unavailable or too slow", cause);
    }
}
