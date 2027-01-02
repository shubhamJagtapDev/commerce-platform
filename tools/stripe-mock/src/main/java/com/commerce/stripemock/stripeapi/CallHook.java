package com.commerce.stripemock.stripeapi;

import org.jspecify.annotations.Nullable;

/** The two places where phase 2 stands around a /v1 call (lld.md, section 7.1). */
public interface CallHook {

    /**
     * Before the work of a call that will be processed. The claim is committed and no transaction is open, so it may
     * wait. If it throws, the call gets a {@code 500} and its key is released.
     */
    Decision beforeProcessing(StripeCall call);

    /**
     * Before every reply, also for a replay, a {@code 409} and a {@code 404}. The change is committed and no transaction
     * is open, so it may wait. If it throws, the caller still gets the real reply.
     *
     * @param decision {@code null} when {@link #beforeProcessing} did not run
     */
    void beforeReply(StripeCall call, @Nullable Decision decision, CallResult result);
}
