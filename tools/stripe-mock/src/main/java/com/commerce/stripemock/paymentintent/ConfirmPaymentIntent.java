package com.commerce.stripemock.paymentintent;

import com.commerce.stripemock.platform.DatabaseTime;
import com.commerce.stripemock.platform.StripeIds;
import com.commerce.stripemock.stripeapi.EventCaller;
import com.commerce.stripemock.stripeapi.StripeException;
import com.commerce.stripemock.stripeapi.StripeReplies;
import com.commerce.stripemock.stripeapi.StripeReply;
import com.commerce.stripemock.webhook.EventType;
import com.commerce.stripemock.webhook.EventWriter;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import org.springframework.stereotype.Component;

@Component
class ConfirmPaymentIntent {

    private final PaymentIntents paymentIntentsRepo;
    private final StripeReplies replies;
    private final StripeIds ids;
    private final Clock clock;
    private final EntityManager entityManager;
    private final EventWriter eventWriter;

    ConfirmPaymentIntent(
            PaymentIntents paymentIntentsRepo,
            StripeReplies replies,
            StripeIds ids,
            Clock clock,
            EntityManager entityManager,
            EventWriter eventWriter) {
        this.paymentIntentsRepo = paymentIntentsRepo;
        this.replies = replies;
        this.ids = ids;
        this.clock = clock;
        this.entityManager = entityManager;
        this.eventWriter = eventWriter;
    }

    StripeReply run(ConfirmCommand command, EventCaller eventCaller) {
        // We lock first, so that second confirm on same pi_ waits here, and then reads the new status.
        var paymentIntent = paymentIntentsRepo
                .lockById(command.intentId())
                .orElseThrow(() -> StripeException.noSuchIntent(command.intentId(), "intent"));

        var testCard = TestCard.find(command.paymentMethod())
                .orElseThrow(() -> StripeException.noSuchPaymentMethod(
                        command.paymentMethod(), PaymentIntentReply.of(paymentIntent)));

        // replies.of(exception) makes a reply from an exception object and throws nothing.
        // So the transaction commits and the 400 is saved.
        if (!paymentIntent.canConfirm()) {
            return replies.of(StripeException.unexpectedState(
                    "confirm", paymentIntent.getStatus().value, PaymentIntentReply.of(paymentIntent)));
        }
        if (paymentIntent.isRedirectsAllowed() && command.returnUrl() == null) {
            return replies.of(StripeException.returnUrlRequired());
        }
        return succeed(paymentIntent, testCard, eventCaller);
    }

    private StripeReply succeed(PaymentIntent paymentIntent, TestCard testCard, EventCaller eventCaller) {
        var charge = Charge.succeeded(ids.charge(), paymentIntent, testCard, DatabaseTime.now(clock));

        entityManager.persist(charge);
        // No save: Hibernate sees the change of a loaded entity and writes it before the commit.
        paymentIntent.succeed(charge.getId());

        var reply = PaymentIntentReply.of(paymentIntent);
        eventWriter.write(EventType.PAYMENT_INTENT_SUCCEEDED, reply, paymentIntent.getScenarioLabel(), eventCaller);
        return replies.ok(reply, paymentIntent.getId());
    }
}
