package com.commerce.catalog.problem;

/** The request body is not JSON. Reported as 415 UNSUPPORTED_MEDIA_TYPE. */
public final class UnsupportedMediaTypeException extends CatalogProblemException {
    public UnsupportedMediaTypeException() {
        super(ProblemCode.UNSUPPORTED_MEDIA_TYPE, "The request body must be application/json");
    }
}
