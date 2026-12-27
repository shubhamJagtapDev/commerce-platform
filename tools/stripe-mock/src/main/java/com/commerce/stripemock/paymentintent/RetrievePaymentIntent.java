package com.commerce.stripemock.paymentintent;

import com.commerce.stripemock.stripeapi.StripeException;
import com.commerce.stripemock.stripeapi.StripeReplies;
import com.commerce.stripemock.stripeapi.StripeReply;
import org.springframework.stereotype.Component;

/** Runs inside the transaction of {@code StripeCalls}. */
@Component
class RetrievePaymentIntent {

    private final PaymentIntents intents;
    private final StripeReplies replies;

    RetrievePaymentIntent(PaymentIntents intents, StripeReplies replies) {
        this.intents = intents;
        this.replies = replies;
    }

    StripeReply run(String id) {
        var intent = intents.findById(id).orElseThrow(() -> StripeException.noSuchIntent(id, "intent"));
        return replies.ok(PaymentIntentReply.of(intent), intent.getId());
    }
}
