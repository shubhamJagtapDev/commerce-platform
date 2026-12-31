package com.commerce.stripemock.paymentintent;

import java.time.Instant;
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
        @Nullable LastPaymentError lastPaymentError,
        @Nullable NextAction nextAction,
        @Nullable Long canceledAt,
        @Nullable CancellationReason cancellationReason) {

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record LastPaymentError(
            String type, @Nullable String code, DeclineCode declineCode, String charge, String message) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record NextAction(String type, UseStripeSdk useStripeSdk) {

        @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
        record UseStripeSdk(String type) {}

        static final NextAction USE_STRIPE_SDK =
                new NextAction("use_stripe_sdk", new UseStripeSdk("three_d_secure_redirect"));
    }

    /** {@code latestCharge} is the charge of {@code latest_charge_id}, or {@code null} when the intent has none. */
    static PaymentIntentReply of(PaymentIntent intent, @Nullable Charge latestCharge) {
        Instant canceledAt = intent.getCanceledAt();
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
                intent.getLatestChargeId(),
                lastPaymentError(intent, latestCharge),
                intent.getStatus() == PaymentIntentStatus.REQUIRES_ACTION ? NextAction.USE_STRIPE_SDK : null,
                canceledAt == null ? null : canceledAt.getEpochSecond(),
                intent.getCancellationReason());
    }

    /** The rule of schema.md, section 3. No column holds the error, so a later success clears it with no write. */
    private static @Nullable LastPaymentError lastPaymentError(PaymentIntent intent, @Nullable Charge latestCharge) {
        if (intent.getStatus() != PaymentIntentStatus.REQUIRES_PAYMENT_METHOD || latestCharge == null) {
            return null;
        }
        DeclineCode declineCode = latestCharge.getDeclineCode();
        if (declineCode == null) {
            return null;
        }
        return new LastPaymentError(
                "card_error", latestCharge.getFailureCode(), declineCode, latestCharge.getId(), declineCode.message);
    }
}
