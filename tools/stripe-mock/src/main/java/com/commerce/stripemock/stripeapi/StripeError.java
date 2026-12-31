package com.commerce.stripemock.stripeapi;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.jspecify.annotations.Nullable;

/** The members of Stripe's error body, in Stripe's order (api.md, section 2.6). An empty member is left out. */
@JsonInclude(JsonInclude.Include.NON_NULL)
record StripeError(
        String type,
        @Nullable String code,
        @JsonProperty("decline_code") @Nullable String declineCode,
        @Nullable String param,
        String message,
        @JsonProperty("payment_intent") @Nullable Object paymentIntent) {

    /** For an error that does not show the intent. */
    StripeError(String type, @Nullable String code, @Nullable String param, String message) {
        this(type, code, null, param, message, null);
    }
}
