package com.commerce.stripemock.refund;

import com.commerce.stripemock.paymentintent.Charges;
import com.commerce.stripemock.stripeapi.StripeException;
import com.commerce.stripemock.stripeapi.StripeReplies;
import com.commerce.stripemock.stripeapi.StripeReply;
import org.springframework.stereotype.Component;

/** Runs inside the transaction of {@code StripeCalls}. */
@Component
class RetrieveRefund {

    private final Refunds refundsRepo;
    private final Charges chargesRepo;
    private final StripeReplies replies;

    RetrieveRefund(Refunds refundsRepo, Charges chargesRepo, StripeReplies replies) {
        this.refundsRepo = refundsRepo;
        this.chargesRepo = chargesRepo;
        this.replies = replies;
    }

    StripeReply run(String id) {
        var refund = refundsRepo.findById(id).orElseThrow(() -> StripeException.noSuchRefund(id));
        var charge = chargesRepo.findById(refund.getChargeId()).orElseThrow();
        return replies.ok(RefundReply.of(refund, charge), refund.getId());
    }
}
