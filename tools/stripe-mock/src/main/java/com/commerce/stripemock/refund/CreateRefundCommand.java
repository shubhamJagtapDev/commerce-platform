package com.commerce.stripemock.refund;

import com.commerce.stripemock.stripeapi.StripeException;
import com.commerce.stripemock.stripeapi.StripeForm;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** The checked parameters of a refund create (api.md, section 3.5). With no {@code amount}, the rest is refunded. */
record CreateRefundCommand(String intentId, @Nullable Long amount, Map<String, String> metadata) {

    private static final Set<String> ACCEPTED = Set.of("payment_intent", "amount", StripeForm.METADATA);
    private static final Set<String> NOT_SUPPORTED = Set.of("charge", "reason");

    static CreateRefundCommand from(StripeForm form) {
        form.rejectUnknown(ACCEPTED, NOT_SUPPORTED);
        String intentId = form.requiredText("payment_intent");
        Long amount = form.optionalInteger("amount");
        if (amount != null && amount < 1) {
            throw StripeException.integerTooSmall("amount", 1);
        }
        return new CreateRefundCommand(intentId, amount, form.metadata());
    }

    /** Only the scenario of the refund is its own label. An {@code order_id} on it is plain metadata. */
    @Nullable
    String labelOr(@Nullable String intentLabel) {
        String ownLabel = metadata.get("scenario");
        return ownLabel == null ? intentLabel : ownLabel;
    }
}
