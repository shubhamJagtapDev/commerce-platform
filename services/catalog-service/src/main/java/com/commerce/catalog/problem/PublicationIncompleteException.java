package com.commerce.catalog.problem;

import com.commerce.catalog.domain.Violation;
import java.util.List;

/** The draft lacks a part that a public product needs. Nothing changes. Reported as 422 with the field list. */
public final class PublicationIncompleteException extends CatalogProblemException {
    public PublicationIncompleteException(List<Violation> violations) {
        super(ProblemCode.PUBLICATION_INCOMPLETE, "The draft is not complete", violations);
    }
}
