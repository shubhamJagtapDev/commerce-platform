package com.commerce.stripemock.stripeapi;

import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/** No fault and no journal. Slice 119-1 replaces this class with the fault rules (lld.md, section 7). */
@Component
class NoCallHook implements CallHook {

    @Override
    public Decision beforeProcessing(StripeCall call) {
        return Decision.proceed();
    }

    @Override
    public void beforeReply(StripeCall call, @Nullable Decision decision, CallResult result) {}
}
