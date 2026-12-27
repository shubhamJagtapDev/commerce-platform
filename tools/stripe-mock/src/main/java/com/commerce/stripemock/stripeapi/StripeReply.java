package com.commerce.stripemock.stripeapi;

import org.jspecify.annotations.Nullable;

/** A reply as text. Idempotency (116-2) saves this text and sends it again. */
public record StripeReply(
        int statusCode, String body, @Nullable String objectId) {}
