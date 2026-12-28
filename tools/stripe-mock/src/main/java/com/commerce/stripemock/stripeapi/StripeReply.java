package com.commerce.stripemock.stripeapi;

import org.jspecify.annotations.Nullable;

/** A reply as text. For an idempotency key, this text is saved and sent again unchanged. */
public record StripeReply(
        int statusCode, String body, @Nullable String objectId) {}
