package com.commerce.stripemock.paymentintent;

import java.util.Map;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * The PaymentIntent object (api.md, section 2.7). The order of the components is the order of the JSON fields. An empty
 * field shows as {@code null}.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
record PaymentIntentReply(
        String id,
        String object,
        long amount,
        long amountReceived,
        String currency,
        PaymentIntentStatus status,
        CaptureMethod captureMethod,
        long created,
        boolean livemode,
        Map<String, String> metadata,
        @Nullable String latestCharge,
        @Nullable Object lastPaymentError,
        @Nullable Object nextAction,
        @Nullable Long canceledAt,
        @Nullable String cancellationReason) {

    static PaymentIntentReply of(PaymentIntent intent) {
        // A new intent has no charge and is not canceled. The slices 116-3 to 116-5 fill these fields.
        return new PaymentIntentReply(
                intent.getId(),
                "payment_intent",
                intent.getAmount(),
                intent.getStatus() == PaymentIntentStatus.SUCCEEDED ? intent.getAmount() : 0,
                intent.getCurrency(),
                intent.getStatus(),
                intent.getCaptureMethod(),
                intent.getCreatedAt().getEpochSecond(),
                false,
                intent.getMetadata(),
                null,
                null,
                null,
                null,
                null);
    }
}
