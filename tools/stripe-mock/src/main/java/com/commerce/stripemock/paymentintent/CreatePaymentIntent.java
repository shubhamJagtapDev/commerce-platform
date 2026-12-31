package com.commerce.stripemock.paymentintent;

import com.commerce.stripemock.platform.DatabaseTime;
import com.commerce.stripemock.platform.StripeIds;
import com.commerce.stripemock.stripeapi.StripeReplies;
import com.commerce.stripemock.stripeapi.StripeReply;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import org.springframework.stereotype.Component;

/** Runs inside the transaction of {@code StripeCalls}. */
@Component
class CreatePaymentIntent {

    private final EntityManager entityManager;
    private final StripeIds ids;
    private final StripeReplies replies;
    private final Clock clock;

    CreatePaymentIntent(EntityManager entityManager, StripeIds ids, StripeReplies replies, Clock clock) {
        this.entityManager = entityManager;
        this.ids = ids;
        this.replies = replies;
        this.clock = clock;
    }

    StripeReply run(CreateCommand command) {
        var intent = new PaymentIntent(ids.paymentIntent(), command, DatabaseTime.now(clock));
        // persist, not save: the ID is set in code, so save would first run a SELECT.
        entityManager.persist(intent);
        return replies.ok(PaymentIntentReply.of(intent, null), intent.getId());
    }
}
