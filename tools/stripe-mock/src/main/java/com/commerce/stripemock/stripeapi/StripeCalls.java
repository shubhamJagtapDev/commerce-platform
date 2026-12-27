package com.commerce.stripemock.stripeapi;

import java.util.Objects;
import java.util.function.Supplier;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The shared steps of every /v1 call (lld.md, section 3.2): one transaction for the work, then the HTTP response. It
 * ignores {@code Idempotency-Key} until the slice 116-2.
 */
@Component
public class StripeCalls {

    private final TransactionTemplate transaction;
    private final StripeReplies replies;

    StripeCalls(TransactionTemplate transaction, StripeReplies replies) {
        this.transaction = transaction;
        this.replies = replies;
    }

    public ResponseEntity<String> run(Supplier<StripeReply> work) {
        StripeReply reply = Objects.requireNonNull(transaction.execute(status -> work.get()));
        return replies.toResponse(reply);
    }
}
