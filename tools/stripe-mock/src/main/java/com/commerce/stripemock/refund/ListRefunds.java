package com.commerce.stripemock.refund;

import com.commerce.stripemock.paymentintent.Charges;
import com.commerce.stripemock.paymentintent.PaymentIntents;
import com.commerce.stripemock.stripeapi.StripeException;
import com.commerce.stripemock.stripeapi.StripeReplies;
import com.commerce.stripemock.stripeapi.StripeReply;
import java.util.List;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;

/** Runs inside the transaction of {@code StripeCalls}. */
@Component
class ListRefunds {

    private final PaymentIntents paymentIntentsRepo;
    private final Charges chargesRepo;
    private final Refunds refundsRepo;
    private final StripeReplies replies;

    ListRefunds(PaymentIntents paymentIntentsRepo, Charges chargesRepo, Refunds refundsRepo, StripeReplies replies) {
        this.paymentIntentsRepo = paymentIntentsRepo;
        this.chargesRepo = chargesRepo;
        this.refundsRepo = refundsRepo;
        this.replies = replies;
    }

    StripeReply run(ListRefundsCommand command) {
        var paymentIntent = paymentIntentsRepo
                .findById(command.intentId())
                .orElseThrow(() -> StripeException.noSuchIntent(command.intentId(), "payment_intent"));
        // The charge of a paid intent is its latest one. Without a charge there is no refund.
        var charge = chargesRepo.latestOf(paymentIntent);
        if (charge == null) {
            return replies.ok(RefundListReply.of(List.of(), false), paymentIntent.getId());
        }

        // One more than the caller wants: the extra row is not in the reply, it only shows that more exist.
        List<Refund> refundsFound =
                refundsRepo.findByChargeIdOrderByCreatedAtDescIdDesc(charge.getId(), Limit.of(command.limit() + 1));
        List<RefundReply> page = refundsFound.stream()
                .limit(command.limit())
                .map(refund -> RefundReply.of(refund, charge))
                .toList();
        return replies.ok(RefundListReply.of(page, refundsFound.size() > command.limit()), paymentIntent.getId());
    }
}
