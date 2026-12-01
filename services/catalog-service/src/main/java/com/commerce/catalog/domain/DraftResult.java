package com.commerce.catalog.domain;

import java.util.List;

/** The result of {@link DraftRules#check}. */
public sealed interface DraftResult {
    /** Every supplied value obeys the rules. */
    record Valid(Draft draft) implements DraftResult {}

    /** At least one value breaks a rule. Nothing may be saved. */
    record Invalid(List<Violation> violations) implements DraftResult {
        public Invalid {
            violations = List.copyOf(violations);
        }
    }
}
