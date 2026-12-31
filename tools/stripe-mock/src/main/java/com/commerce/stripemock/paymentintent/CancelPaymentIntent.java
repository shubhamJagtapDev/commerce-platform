package com.commerce.stripemock.paymentintent;

import com.commerce.stripemock.platform.DatabaseTime;
import com.commerce.stripemock.stripeapi.EventCaller;
import com.commerce.stripemock.stripeapi.StripeException;
import com.commerce.stripemock.stripeapi.StripeReplies;
import com.commerce.stripemock.stripeapi.StripeReply;
import com.commerce.stripemock.webhook.EventType;
import com.commerce.stripemock.webhook.EventWriter;
import java.time.Clock;
import org.springframework.stereotype.Component;

/** Runs inside the transaction of {@code StripeCalls}. */
@Component
class CancelPaymentIntent {

    private final PaymentIntents paymentIntentsRepo;
    private final Charges chargesRepo;
    private final StripeReplies replies;
    private final Clock clock;
    private final EventWriter eventWriter;

    CancelPaymentIntent(
            PaymentIntents paymentIntentsRepo,
            Charges chargesRepo,
            StripeReplies replies,
            Clock clock,
            EventWriter eventWriter) {
        this.paymentIntentsRepo = paymentIntentsRepo;
        this.chargesRepo = chargesRepo;
        this.replies = replies;
        this.clock = clock;
        this.eventWriter = eventWriter;
    }

    StripeReply run(CancelCommand command, EventCaller eventCaller) {
        // The lock comes first: a cancel waits here for a running confirm, and then reads the status that it left.
        var paymentIntent = paymentIntentsRepo
                .lockById(command.intentId())
                .orElseThrow(() -> StripeException.noSuchIntent(command.intentId(), "intent"));

        // Returned, not thrown: the 400 is saved for the key.
        if (!paymentIntent.canCancel()) {
            return replies.of(
                    StripeException.unexpectedState("cancel", paymentIntent.getStatus().value, replyOf(paymentIntent)));
        }
        paymentIntent.cancel(command.reason(), DatabaseTime.now(clock));

        var reply = replyOf(paymentIntent);
        eventWriter.write(EventType.PAYMENT_INTENT_CANCELED, reply, paymentIntent.getScenarioLabel(), eventCaller);
        return replies.ok(reply, paymentIntent.getId());
    }

    private PaymentIntentReply replyOf(PaymentIntent paymentIntent) {
        return PaymentIntentReply.of(paymentIntent, chargesRepo.latestOf(paymentIntent));
    }
}
