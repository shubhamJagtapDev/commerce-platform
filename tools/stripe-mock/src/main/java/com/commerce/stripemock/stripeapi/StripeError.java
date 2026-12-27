package com.commerce.stripemock.stripeapi;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.jspecify.annotations.Nullable;

/** The members of Stripe's error body, in Stripe's order (api.md, section 2.6). An empty member is left out. */
@JsonInclude(JsonInclude.Include.NON_NULL)
record StripeError(
        String type, @Nullable String code, @Nullable String param, String message) {}
