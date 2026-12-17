package com.commerce.catalog.problem;

/** The product has no public variant with the requested ID. Reported as 404 VARIANT_NOT_FOUND. */
public final class VariantNotFoundException extends CatalogProblemException {
    public VariantNotFoundException() {
        super(ProblemCode.VARIANT_NOT_FOUND, "The product has no public variant with this ID");
    }
}
