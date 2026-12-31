package com.commerce.stripemock.paymentintent;

import com.commerce.stripemock.stripeapi.StripeForm;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** The checked parameters of a confirm (api.md, section 3.2). */
record ConfirmCommand(
        String intentId, String paymentMethod, @Nullable String returnUrl) {

    private static final Set<String> ACCEPTED = Set.of("payment_method", "return_url");
    private static final Set<String> NOT_SUPPORTED = Set.of("confirmation_token", "error_on_requires_action");

    /** The checks run in the order of api.md, section 2.3: the first one that fails is the reply. */
    static ConfirmCommand from(String intentId, StripeForm form) {
        form.rejectUnknown(ACCEPTED, NOT_SUPPORTED);
        String paymentMethod = form.requiredText("payment_method");
        String returnUrl = form.optionalText("return_url");
        return new ConfirmCommand(intentId, paymentMethod, returnUrl);
    }
}
