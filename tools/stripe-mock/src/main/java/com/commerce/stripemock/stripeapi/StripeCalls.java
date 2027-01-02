package com.commerce.stripemock.stripeapi;

import com.commerce.stripemock.platform.LogField;
import java.util.Objects;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.slf4j.MDC;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The shared steps of every /v1 call (lld.md, section 3.2): claim the idempotency key, do the work and save its reply in
 * one transaction, then answer. {@link CallHook} runs before the work and before the answer.
 */
@Slf4j
@Component
public class StripeCalls {

    private static final int MAX_RELEASE_CLAIM_TRIES = 2;

    private final TransactionTemplate transaction;
    private final StripeReplies replies;
    private final IdempotencyClaims idempotencyClaims;
    private final CallHook hook;

    StripeCalls(
            TransactionTemplate transaction,
            StripeReplies replies,
            IdempotencyClaims idempotencyClaims,
            CallHook hook) {
        this.transaction = transaction;
        this.replies = replies;
        this.idempotencyClaims = idempotencyClaims;
        this.hook = hook;
    }

    /**
     * {@code work} returns a reply to commit, or throws to undo (lld.md, section 3.3). It commits at most once for each
     * key, while the row of the key is kept. After an undo, the same key runs it again.
     */
    public ResponseEntity<String> run(StripeCall call, Supplier<StripeReply> work) {
        if (call.label() != null) {
            // StripeHeadersFilter clears it, because it writes its log line after this method returns.
            MDC.put(LogField.LABEL, call.label());
        }
        if (call.idempotencyKey() == null) {
            return process(call, work);
        }
        ClaimResult result;
        try {
            result = idempotencyClaims.claim(call);
        } catch (RuntimeException unexpected) {
            // The insert can have worked although its answer was lost.
            return answer(call, null, fail(call, unexpected));
        }
        return switch (result) {
            case ClaimResult.Claimed() -> process(call, work);
            case ClaimResult.Saved(var reply, var originalRequestId) -> replay(call, reply, originalRequestId);
            case ClaimResult.InUse() -> answer(call, null, replies.of(StripeException.keyInUse(call.requiredKey())));
            case ClaimResult.OtherBody() -> answer(call, null, replies.of(StripeException.anotherBody()));
        };
    }

    /**
     * The errors are caught outside the transaction: the rollback must be finished before the release, and some errors
     * appear only at the commit. The hook also runs outside it, because the hook may wait.
     */
    private ResponseEntity<String> process(StripeCall call, Supplier<StripeReply> work) {
        Decision decision = Decision.proceed();
        StripeReply reply;
        try {
            decision = hook.beforeProcessing(call);
            reply = switch (decision) {
                case Decision.Proceed _ -> workAndSave(call, work);
                case Decision.Refuse refuse -> refuse(call, refuse);
            };
        } catch (StripeException refused) {
            releaseClaim(call);
            reply = replies.of(refused);
        } catch (RuntimeException unexpected) {
            reply = fail(call, unexpected);
        }
        return answer(call, decision, reply);
    }

    /** The work does not run. The claim must still end: with the saved reply, or with a release. */
    private StripeReply refuse(StripeCall call, Decision.Refuse refuse) {
        if (call.idempotencyKey() != null && refuse.saveForKey()) {
            idempotencyClaims.save(call, refuse.reply());
        } else {
            releaseClaim(call);
        }
        return refuse.reply();
    }

    private ResponseEntity<String> answer(StripeCall call, @Nullable Decision decision, StripeReply reply) {
        beforeReply(call, decision, reply, false);
        return replies.toResponse(reply);
    }

    private ResponseEntity<String> replay(StripeCall call, StripeReply saved, String originalRequestId) {
        beforeReply(call, null, saved, true);
        return replies.toReplay(saved, originalRequestId);
    }

    /** It never throws: the change is already committed, so a {@code 500} would tell the caller something false. */
    private void beforeReply(StripeCall call, @Nullable Decision decision, StripeReply reply, boolean replayed) {
        try {
            String objectId = call.objectId() == null ? replies.objectIdOf(reply) : call.objectId();
            hook.beforeReply(call, decision, new CallResult(reply.statusCode(), objectId, replayed));
        } catch (RuntimeException failed) {
            log.error("The hook before the reply failed. The caller still gets the real reply", failed);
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
        log.error("{} failed", call.operation().value, unexpected);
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
