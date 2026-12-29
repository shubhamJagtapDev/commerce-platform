package com.commerce.stripemock.paymentintent;

import com.commerce.stripemock.stripeapi.StripeException;
import com.commerce.stripemock.stripeapi.StripeReplies;
import com.commerce.stripemock.stripeapi.StripeReply;
import org.springframework.stereotype.Component;

/** Runs inside the transaction of {@code StripeCalls}. */
@Component
class RetrievePaymentIntent {

    private final PaymentIntents paymentIntentsRepo;
    private final Charges chargesRepo;
    private final StripeReplies replies;

    RetrievePaymentIntent(PaymentIntents paymentIntentsRepo, Charges chargesRepo, StripeReplies replies) {
        this.paymentIntentsRepo = paymentIntentsRepo;
        this.chargesRepo = chargesRepo;
        this.replies = replies;
    }

    StripeReply run(String id) {
        var intent = paymentIntentsRepo.findById(id).orElseThrow(() -> StripeException.noSuchIntent(id, "intent"));
        return replies.ok(PaymentIntentReply.of(intent, chargesRepo.latestOf(intent)), intent.getId());
    }
}
