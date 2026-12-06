package com.commerce.catalog.problem;

/** The command expects an older version of the product. Reported as 409 VERSION_CONFLICT with the current version. */
public final class VersionConflictException extends CatalogProblemException {
    public VersionConflictException(long currentVersion) {
        super(ProblemCode.VERSION_CONFLICT, "The expected version is not current", currentVersion);
    }
}
