package com.commerce.catalog.problem;

import java.net.URI;
import java.util.Locale;
import org.springframework.http.HttpStatus;

/**
 * The one list of stable machine-readable problem codes of Catalog. To add a failure, add a constant here and throw a
 * {@link CatalogProblemException} with it. The type URI is {@code urn:commerce:problem:<code in lowercase with hyphens>}.
 */
public enum ProblemCode {
    INVALID_REQUEST(HttpStatus.BAD_REQUEST, "Invalid request"),
    FORBIDDEN(HttpStatus.FORBIDDEN, "Forbidden"),
    PRODUCT_NOT_FOUND(HttpStatus.NOT_FOUND, "Product not found"),
    IDEMPOTENCY_CONFLICT(HttpStatus.CONFLICT, "Idempotency conflict"),
    REQUEST_TOO_LARGE(HttpStatus.CONTENT_TOO_LARGE, "Request too large"),
    UNSUPPORTED_MEDIA_TYPE(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Unsupported media type"),
    DRAFT_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "The draft has invalid values"),
    DEPENDENCY_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "Dependency unavailable");

    private final HttpStatus status;
    private final String title;

    ProblemCode(HttpStatus status, String title) {
        this.status = status;
        this.title = title;
    }

    public HttpStatus status() {
        return status;
    }

    public String title() {
        return title;
    }

    public URI type() {
        return URI.create(
                "urn:commerce:problem:" + name().toLowerCase(Locale.ROOT).replace('_', '-'));
    }
}
