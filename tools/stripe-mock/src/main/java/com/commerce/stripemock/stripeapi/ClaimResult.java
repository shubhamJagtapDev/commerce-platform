package com.commerce.stripemock.stripeapi;

/** What the row of an idempotency key says about a call (schema.md, section 6.1). */
sealed interface ClaimResult {
    /** The call owns the key and must do the work. */
    record Claimed() implements ClaimResult {}

    /** An earlier call did the work. {@code originalRequestId} is the {@code Request-Id} of that call. */
    record Saved(StripeReply reply, String originalRequestId) implements ClaimResult {}

    /** Another call with the same key and body still runs. */
    record InUse() implements ClaimResult {}

    /** The key was first used with another body. */
    record OtherBody() implements ClaimResult {}
}
