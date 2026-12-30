package com.commerce.stripemock.refund;

import com.commerce.stripemock.paymentintent.Charge;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * The Refund object (api.md, section 2.7). The order of the components is the order of the JSON fields. An empty field
 * shows as {@code null}.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
record RefundReply(
        String id,
        String object,
        long amount,
        String currency,
        RefundStatus status,
        String paymentIntent,
        String charge,
        long created,
        Map<String, String> metadata,
        @Nullable String failureReason,
        @Nullable String failureBalanceTransaction,
        @Nullable String pendingReason) {

    /** {@code charge} is the charge of the refund. */
    static RefundReply of(Refund refund, Charge charge) {
        return new RefundReply(
                refund.getId(),
                "refund",
                refund.getAmount(),
                charge.getCurrency(),
                refund.getStatus(),
                charge.getPaymentIntentId(),
                charge.getId(),
                refund.getCreatedAt().getEpochSecond(),
                refund.getMetadata(),
                refund.getFailureReason(),
                refund.getFailureBalanceTransaction(),
                refund.getPendingReason());
    }
}
