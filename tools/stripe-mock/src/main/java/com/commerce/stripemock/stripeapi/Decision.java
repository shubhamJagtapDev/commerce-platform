package com.commerce.stripemock.stripeapi;

import java.time.Duration;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** What {@link CallHook#beforeProcessing} wants for a call (lld.md, section 7.1). */
public sealed interface Decision {

    /** The normal case: no rule matches. */
    static Decision proceed() {
        return new Proceed(null, Duration.ZERO);
    }

    /**
     * The work runs. {@code StripeCalls} does not wait: it gives this decision to {@link CallHook#beforeReply}, which
     * waits {@code waitBeforeReply} itself.
     */
    record Proceed(@Nullable UUID ruleId, Duration waitBeforeReply) implements Decision {}

    /** The work does not run, and the caller gets {@code reply}. If it is not saved, the same key can run again. */
    record Refuse(StripeReply reply, boolean saveForKey, UUID ruleId) implements Decision {}
}
