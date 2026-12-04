package com.commerce.catalog.problem;

/** No product has the requested ID. Reported as 404 PRODUCT_NOT_FOUND. */
public final class ProductNotFoundException extends CatalogProblemException {
    public ProductNotFoundException() {
        super(ProblemCode.PRODUCT_NOT_FOUND, "The product does not exist");
    }
}
