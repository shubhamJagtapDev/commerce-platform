package com.commerce.catalog.problem;

public final class VariantIdentityConflictException extends CatalogProblemException {
    public VariantIdentityConflictException() {
        super(ProblemCode.VARIANT_IDENTITY_CONFLICT, "A public variant must keep its options");
    }
}
