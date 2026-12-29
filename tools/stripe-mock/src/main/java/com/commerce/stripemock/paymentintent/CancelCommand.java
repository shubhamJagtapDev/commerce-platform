package com.commerce.stripemock.paymentintent;

import com.commerce.stripemock.stripeapi.StripeForm;
import java.util.Arrays;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** The checked parameters of a cancel (api.md, section 3.4). */
record CancelCommand(String intentId, @Nullable CancellationReason reason) {

    private static final Set<String> ACCEPTED = Set.of("cancellation_reason");

    static CancelCommand from(String intentId, StripeForm form) {
        form.rejectUnknown(ACCEPTED, Set.of());
        CancellationReason reason = form.optionalChoice(
                "cancellation_reason", Arrays.asList(CancellationReason.values()), choice -> choice.value);
        return new CancelCommand(intentId, reason);
    }
}
