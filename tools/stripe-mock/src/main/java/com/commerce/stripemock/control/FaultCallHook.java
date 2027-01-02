package com.commerce.stripemock.control;

import com.commerce.stripemock.stripeapi.CallHook;
import com.commerce.stripemock.stripeapi.CallResult;
import com.commerce.stripemock.stripeapi.Decision;
import com.commerce.stripemock.stripeapi.StripeCall;
import com.commerce.stripemock.stripeapi.StripeException;
import com.commerce.stripemock.stripeapi.StripeReplies;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/** Applies the fault rules to the /v1 calls, and writes the calls in the journal (flows.md, section 11). */
@Slf4j
@Component
class FaultCallHook implements CallHook {

    private final FaultRuleService faultRules;
    private final JournalService journal;
    private final StripeReplies replies;

    FaultCallHook(FaultRuleService faultRules, JournalService journal, StripeReplies replies) {
        this.faultRules = faultRules;
        this.journal = journal;
        this.replies = replies;
    }

    @Override
    public Decision beforeProcessing(StripeCall call) {
        if (call.label() == null) {
            return Decision.proceed();
        }
        Optional<FaultRule> match = faultRules.useOldest(call.label(), FaultOperation.of(call.operation()));
        if (match.isEmpty()) {
            return Decision.proceed();
        }
        FaultRule rule = match.get();
        log.info(
                "{} uses fault rule {}: {}",
                call.operation().value,
                rule.getId(),
                rule.getAction().type().value);
        return switch (rule.getAction().type()) {
            case ERROR -> refuse(rule);
            // Slice 119-3 adds the two waits. Until then, the rule is used and nothing waits.
            case DELAY -> new Decision.Proceed(rule.getId(), Duration.ZERO);
            case DROP, DUPLICATE -> throw new IllegalStateException("Only a webhook rule has this action");
        };
    }

    /** Stripe saves only the {@code 500} for the key. After the other errors, the same key runs again. */
    private Decision refuse(FaultRule rule) {
        int status = Objects.requireNonNull(rule.getAction().status());
        StripeException error = StripeException.fault(status, rule.getAction().code());
        return new Decision.Refuse(replies.of(error), status == 500, rule.getId());
    }

    /** Every call with a label is in the journal, also one that used no rule. */
    @Override
    public void beforeReply(StripeCall call, @Nullable Decision decision, CallResult result) {
        if (call.label() != null) {
            journal.add(call, ruleIdOf(decision), result);
        }
    }

    private static @Nullable UUID ruleIdOf(@Nullable Decision decision) {
        return switch (decision) {
            case null -> null;
            case Decision.Proceed proceed -> proceed.ruleId();
            case Decision.Refuse refuse -> refuse.ruleId();
        };
    }
}
