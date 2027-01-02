package com.commerce.stripemock.stripeapi;

import org.jspecify.annotations.Nullable;

/** The reply that a call is about to get. {@code objectId} is {@code null} for a create that made nothing. */
public record CallResult(int status, @Nullable String objectId, boolean replayed) {}
