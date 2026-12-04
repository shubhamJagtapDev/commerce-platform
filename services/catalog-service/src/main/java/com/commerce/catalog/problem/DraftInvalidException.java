package com.commerce.catalog.problem;

import com.commerce.catalog.domain.Violation;
import java.util.List;

/** A supplied draft value breaks a rule. Nothing is saved. Reported as 422 DRAFT_INVALID with the field list. */
public final class DraftInvalidException extends CatalogProblemException {
    public DraftInvalidException(List<Violation> violations) {
        super(ProblemCode.DRAFT_INVALID, "The draft has invalid values", violations);
    }
}
