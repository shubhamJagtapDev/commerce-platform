package com.commerce.stripemock.refund;

import com.commerce.stripemock.paymentintent.Charge;
import com.commerce.stripemock.paymentintent.Charges;
import com.commerce.stripemock.paymentintent.PaymentIntents;
import com.commerce.stripemock.platform.DatabaseTime;
import com.commerce.stripemock.platform.StripeIds;
import com.commerce.stripemock.platform.StripeMockProperties;
import com.commerce.stripemock.stripeapi.EventCaller;
import com.commerce.stripemock.stripeapi.StripeException;
import com.commerce.stripemock.stripeapi.StripeReplies;
import com.commerce.stripemock.stripeapi.StripeReply;
import com.commerce.stripemock.webhook.EventType;
import com.commerce.stripemock.webhook.EventWriter;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/** Runs inside the transaction of {@code StripeCalls}. */
@Component
class CreateRefund {

    private final PaymentIntents paymentIntentsRepo;
    private final Charges chargesRepo;
    private final Refunds refundsRepo;
    private final StripeReplies replies;
    private final StripeIds ids;
    private final Clock clock;
    private final EntityManager entityManager;
    private final EventWriter eventWriter;
    private final StripeMockProperties.Refund delays;

    CreateRefund(
            PaymentIntents paymentIntentsRepo,
            Charges chargesRepo,
            Refunds refundsRepo,
            StripeReplies replies,
            StripeIds ids,
            Clock clock,
            EntityManager entityManager,
            EventWriter eventWriter,
            StripeMockProperties properties) {
        this.paymentIntentsRepo = paymentIntentsRepo;
        this.chargesRepo = chargesRepo;
        this.refundsRepo = refundsRepo;
        this.replies = replies;
        this.ids = ids;
        this.clock = clock;
        this.entityManager = entityManager;
        this.eventWriter = eventWriter;
        this.delays = properties.refund();
    }

    StripeReply run(CreateRefundCommand command, EventCaller eventCaller) {
        var paymentIntent = paymentIntentsRepo
                .findById(command.intentId())
                .orElseThrow(() -> StripeException.noSuchIntent(command.intentId(), "id"));

        // Thrown, not returned: the 400 is not saved, so the same key works after the payment.
        var charge = chargesRepo
                .lockSucceededCharge(paymentIntent.getId())
                .orElseThrow(() -> StripeException.noChargeToRefund(paymentIntent.getId()));

        // Read after the lock: a second refund waits above, and then sees the first one here.
        List<Refund> earlierRefunds = refundsRepo.findAllByChargeId(charge.getId());
        boolean hasFailedRefund =
                earlierRefunds.stream().anyMatch(refund -> refund.getStatus().equals(RefundStatus.FAILED));
        // Returned, not thrown: this 400 and the two below are saved for the key.
        if (hasFailedRefund) {
            return replies.of(StripeException.earlierRefundFailed(charge.getId()));
        }

        long refundedAmount;
        // No refund failed, so each one counts: a pending refund also takes its money.
        refundedAmount = earlierRefunds.stream().mapToLong(Refund::getAmount).sum();

        long unRefundedAmount = charge.getAmount() - refundedAmount;

        if (unRefundedAmount == 0) {
            return replies.of(StripeException.chargeAlreadyRefunded(charge.getId()));
        }

        long amount;
        amount = Objects.requireNonNullElse(command.amount(), unRefundedAmount);

        if (amount > unRefundedAmount) {
            return replies.of(StripeException.refundTooLarge(amount, unRefundedAmount, charge.getCurrency()));
        }

        // Only the scenario of the refund is its own label. An order_id on it is plain metadata.
        String ownLabel = command.metadata().get("scenario");
        String label = ownLabel == null ? paymentIntent.getScenarioLabel() : ownLabel;
        var refund = newRefund(charge, amount, command.metadata(), label);
        entityManager.persist(refund);

        var reply = RefundReply.of(refund, charge);

        eventWriter.write(EventType.REFUND_CREATED, reply, label, eventCaller);
        return replies.ok(reply, refund.getId());
    }

    /** The time of the later change goes into the row, so a restart does not lose it. */
    private Refund newRefund(Charge charge, long amount, Map<String, String> metadata, @Nullable String label) {
        String id = ids.refund();
        Instant now = DatabaseTime.now(clock);
        return switch (charge.refundBehavior()) {
            case AT_ONCE -> Refund.succeeded(id, charge, amount, metadata, label, now);
            case FAILS_LATER ->
                Refund.failingLater(id, charge, amount, metadata, label, now, now.plus(delays.failDelay()));
            case SETTLES_LATER ->
                Refund.pending(id, charge, amount, metadata, label, now, now.plus(delays.pendingSettleDelay()));
        };
    }
}
