package com.commerce.stripemock.stripeapi;

import java.util.Objects;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The shared steps of every /v1 call (lld.md, section 3.2): claim the idempotency key, do the work and save its reply in
 * one transaction, then answer.
 */
@Slf4j
@Component
public class StripeCalls {

    private static final int MAX_RELEASE_CLAIM_TRIES = 2;

    private final TransactionTemplate transaction;
    private final StripeReplies replies;
    private final IdempotencyClaims idempotencyClaims;

    StripeCalls(TransactionTemplate transaction, StripeReplies replies, IdempotencyClaims idempotencyClaims) {
        this.transaction = transaction;
        this.replies = replies;
        this.idempotencyClaims = idempotencyClaims;
    }

    /**
     * {@code work} returns a reply to commit, or throws to undo (lld.md, section 3.3). It commits at most once for each
     * key, while the row of the key is kept. After an undo, the same key runs it again.
     */
    public ResponseEntity<String> run(StripeCall call, Supplier<StripeReply> work) {
        if (call.idempotencyKey() == null) {
            StripeReply reply = process(call, work);
            return replies.toResponse(reply);
        }
        ClaimResult result;
        try {
            result = idempotencyClaims.claim(call);
        } catch (RuntimeException unexpected) {
            // The insert can have worked although its answer was lost.
            return replies.toResponse(fail(call, unexpected));
        }
        switch (result) {
            case ClaimResult.Claimed() -> {
                StripeReply workReply = process(call, work);
                return replies.toResponse(workReply);
            }
            case ClaimResult.Saved(var reply, var originalRequestId) -> {
                return replies.toReplay(reply, originalRequestId);
            }
            case ClaimResult.InUse() -> {
                StripeReply keyInUseReply = replies.of(StripeException.keyInUse(call.idempotencyKey()));
                return replies.toResponse(keyInUseReply);
            }
            case ClaimResult.OtherBody() -> {
                StripeReply anotherBodyBadRequestReply = replies.of(StripeException.anotherBody());
                return replies.toResponse(anotherBodyBadRequestReply);
            }
        }
    }

    /**
     * The errors are caught outside the transaction: the rollback must be finished before the release, and some errors
     * appear only at the commit.
     */
    private StripeReply process(StripeCall call, Supplier<StripeReply> work) {
        try {
            return workAndSave(call, work);
        } catch (StripeException refused) {
            releaseClaim(call);
            return replies.of(refused);
        } catch (RuntimeException unexpected) {
            return fail(call, unexpected);
        }
    }

    /** One transaction, so that a change never exists without its saved reply. */
    private StripeReply workAndSave(StripeCall call, Supplier<StripeReply> work) {
        return Objects.requireNonNull(transaction.execute((status) -> {
            StripeReply stripeReply = work.get();
            if (call.idempotencyKey() != null) {
                idempotencyClaims.save(call, stripeReply);
            }
            return stripeReply;
        }));
    }

    /** For a bug or a database error. The reply shows no detail, and the same key can run again. */
    private StripeReply fail(StripeCall call, RuntimeException unexpected) {
        log.error("A /v1 call failed", unexpected);
        releaseClaim(call);
        return replies.of(StripeException.internalError());
    }

    /** It never throws, so the caller always gets the first error. The second try can get another connection. */
    private void releaseClaim(StripeCall call) {
        if (call.idempotencyKey() == null) {
            return;
        }
        for (int attempt = 1; attempt <= MAX_RELEASE_CLAIM_TRIES; attempt++) {
            try {
                idempotencyClaims.release(call);
                return;
            } catch (RuntimeException failed) {
                log.warn("Release of the claim failed, try {}", attempt, failed);
            }
        }
        log.error("The idempotency key stays in use until the next start");
    }
}
