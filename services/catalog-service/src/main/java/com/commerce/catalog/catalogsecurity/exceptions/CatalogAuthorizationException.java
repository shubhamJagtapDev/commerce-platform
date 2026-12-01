package com.commerce.catalog.catalogsecurity.exceptions;

import com.commerce.catalog.problem.CatalogProblemException;
import com.commerce.catalog.problem.ProblemCode;

public final class CatalogAuthorizationException extends CatalogProblemException {
    public CatalogAuthorizationException() {
        super(ProblemCode.FORBIDDEN, "Catalog authorization was denied: grant missing or revoked");
    }
}
