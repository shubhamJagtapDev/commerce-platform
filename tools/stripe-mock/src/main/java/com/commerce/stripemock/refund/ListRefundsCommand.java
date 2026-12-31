package com.commerce.stripemock.refund;

import com.commerce.stripemock.stripeapi.StripeException;
import com.commerce.stripemock.stripeapi.StripeForm;
import java.util.Set;

/** The checked parameters of a refund list (api.md, section 3.7). */
record ListRefundsCommand(String intentId, int limit) {

    private static final Set<String> ACCEPTED = Set.of("payment_intent", "limit");
    private static final Set<String> NOT_SUPPORTED = Set.of("starting_after", "ending_before");
    private static final int DEFAULT_LIMIT = 10;
    private static final int MAX_LIMIT = 100;

    static ListRefundsCommand from(StripeForm form) {
        form.rejectUnknown(ACCEPTED, NOT_SUPPORTED);
        String intentId = form.requiredText("payment_intent");
        Long limit = form.optionalInteger("limit");
        if (limit == null) {
            return new ListRefundsCommand(intentId, DEFAULT_LIMIT);
        }
        if (limit < 1) {
            throw StripeException.integerTooSmall("limit", 1);
        }
        if (limit > MAX_LIMIT) {
            throw StripeException.integerTooLarge("limit", MAX_LIMIT);
        }
        return new ListRefundsCommand(intentId, limit.intValue());
    }
}
