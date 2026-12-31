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
    private final Charges chargesRepo;
    private final StripeReplies replies;
    private final StripeIds ids;
    private final Clock clock;
    private final EntityManager entityManager;
    private final EventWriter eventWriter;

    ConfirmPaymentIntent(
            PaymentIntents paymentIntentsRepo,
            Charges chargesRepo,
            StripeReplies replies,
            StripeIds ids,
            Clock clock,
            EntityManager entityManager,
            EventWriter eventWriter) {
        this.paymentIntentsRepo = paymentIntentsRepo;
        this.chargesRepo = chargesRepo;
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
                .orElseThrow(
                        () -> StripeException.noSuchPaymentMethod(command.paymentMethod(), replyOf(paymentIntent)));

        // replies.of(exception) makes a reply from an exception object and throws nothing.
        // So the transaction commits and the 400 is saved.
        if (!paymentIntent.canConfirm()) {
            return replies.of(StripeException.unexpectedState(
                    "confirm", paymentIntent.getStatus().value, replyOf(paymentIntent)));
        }
        if (paymentIntent.isRedirectsAllowed() && command.returnUrl() == null) {
            return replies.of(StripeException.returnUrlRequired());
        }
        return switch (testCard.confirmResult()) {
            case SUCCEEDS -> succeed(paymentIntent, testCard, eventCaller);
            case DECLINES -> decline(paymentIntent, testCard, eventCaller);
            case REQUIRES_ACTION -> requireAction(paymentIntent);
        };
    }

    private StripeReply succeed(PaymentIntent paymentIntent, TestCard testCard, EventCaller eventCaller) {
        var charge = Charge.succeeded(ids.charge(), paymentIntent, testCard, DatabaseTime.now(clock));

        entityManager.persist(charge);
        // No save: Hibernate sees the change of a loaded entity and writes it before the commit.
        paymentIntent.succeed(charge.getId());

        var reply = PaymentIntentReply.of(paymentIntent, charge);
        eventWriter.write(EventType.PAYMENT_INTENT_SUCCEEDED, reply, paymentIntent.getScenarioLabel(), eventCaller);
        return replies.ok(reply, paymentIntent.getId());
    }

    /** Returns the 402 and does not throw: the failed charge, the event and the saved reply must commit. */
    private StripeReply decline(PaymentIntent paymentIntent, TestCard testCard, EventCaller eventCaller) {
        var charge = Charge.failed(ids.charge(), paymentIntent, testCard, DatabaseTime.now(clock));

        entityManager.persist(charge);
        paymentIntent.decline(charge.getId());

        var reply = PaymentIntentReply.of(paymentIntent, charge);
        eventWriter.write(
                EventType.PAYMENT_INTENT_PAYMENT_FAILED, reply, paymentIntent.getScenarioLabel(), eventCaller);
        var declineCode = testCard.declineCode();
        return replies.of(StripeException.cardDeclined(declineCode.value, declineCode.message, reply));
    }

    /** No charge and no event: the card was not charged, and DEC-007 does not have Stripe's event for it. */
    private StripeReply requireAction(PaymentIntent paymentIntent) {
        paymentIntent.requireAction();
        return replies.ok(replyOf(paymentIntent), paymentIntent.getId());
    }

    private PaymentIntentReply replyOf(PaymentIntent paymentIntent) {
        return PaymentIntentReply.of(paymentIntent, chargesRepo.latestOf(paymentIntent));
    }
}
