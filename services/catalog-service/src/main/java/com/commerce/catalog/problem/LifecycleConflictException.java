package com.commerce.catalog.problem;

/** The state of the product does not allow the command. Reported as 409 LIFECYCLE_CONFLICT. */
public final class LifecycleConflictException extends CatalogProblemException {
    public LifecycleConflictException() {
        super(ProblemCode.LIFECYCLE_CONFLICT, "The product state does not allow this command");
    }
}
