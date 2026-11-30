package com.commerce.catalog.catalogsecurity.exceptions;

import com.commerce.catalog.problem.CatalogProblemException;
import com.commerce.catalog.problem.ProblemCode;

public final class IdempotencyConflictException extends CatalogProblemException {
    public IdempotencyConflictException() {
        super(ProblemCode.IDEMPOTENCY_CONFLICT, "The idempotency key is already in use");
    }
}
