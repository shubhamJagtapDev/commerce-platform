package com.commerce.stripemock.stripeapi;

import org.jspecify.annotations.Nullable;

/** The call that causes an event (api.md, section 5.1). The key is {@code null} when the call has none. */
public record EventCaller(
        @Nullable String requestId, @Nullable String idempotencyKey) {}
