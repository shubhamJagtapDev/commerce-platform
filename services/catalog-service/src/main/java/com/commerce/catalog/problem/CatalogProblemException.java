package com.commerce.catalog.problem;

import com.commerce.catalog.domain.Violation;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Base of every expected failure that Catalog reports to a client as a problem response. One handler in
 * {@code GlobalProblemHandler} maps it, so a new failure needs no new handler. The message is for logs only. It must
 * not contain rejected values, tokens, or keys.
 */
public abstract class CatalogProblemException extends RuntimeException {
    private final ProblemCode code;
    private final List<Violation> violations;
    private final @Nullable Long currentVersion;

    protected CatalogProblemException(ProblemCode code, String message) {
        this(code, message, List.of());
    }

    protected CatalogProblemException(ProblemCode code, String message, List<Violation> violations) {
        super(message);
        this.code = code;
        this.violations = List.copyOf(violations);
        this.currentVersion = null;
    }

    protected CatalogProblemException(ProblemCode code, String message, @Nullable Throwable cause) {
        super(message, cause);
        this.code = code;
        this.violations = List.of();
        this.currentVersion = null;
    }

    protected CatalogProblemException(ProblemCode code, String message, long currentVersion) {
        super(message);
        this.code = code;
        this.violations = List.of();
        this.currentVersion = currentVersion;
    }

    public ProblemCode code() {
        return code;
    }

    /** The rejected fields. Empty when the problem is not about field values. */
    public List<Violation> violations() {
        return violations;
    }

    /** The version the product has now. Null when the problem is not about a version. */
    public @Nullable Long currentVersion() {
        return currentVersion;
    }
}
