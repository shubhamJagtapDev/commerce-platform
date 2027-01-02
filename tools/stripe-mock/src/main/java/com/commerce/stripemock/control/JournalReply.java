package com.commerce.stripemock.control;

import com.commerce.stripemock.webhook.EventType;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** What stripe-mock saw for one label (api.md, section 6.4). */
@Schema(name = "Journal")
record JournalReply(String scenario, List<Entry> entries, JournalObjects objects) {

    /** {@code id} is not in the JSON. It orders two entries of the same time. */
    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "kind")
    @JsonSubTypes({
        @JsonSubTypes.Type(value = CallEntry.class, name = "call"),
        @JsonSubTypes.Type(value = DeliveryEntry.class, name = "delivery")
    })
    sealed interface Entry {

        String id();

        Instant at();
    }

    @Schema(name = "CallEntry", description = "One /v1 call of the label.")
    record CallEntry(
            @JsonIgnore String id,
            @Schema(description = "When the call arrived.") Instant at,
            FaultOperation operation,

            @Schema(description = "null when the call failed before an object was known.") @Nullable
            String objectId,

            @Nullable String idempotencyKey,

            @Schema(description = "true when the reply was the saved reply of an earlier call with the same key.")
            boolean replayed,

            @Schema(description = "The HTTP status of the reply.")
            int status,

            @Schema(description = "The rule that the call used. It can be deleted since.") @Nullable
            UUID faultRuleId)
            implements Entry {

        static CallEntry of(JournalEntry entry) {
            return new CallEntry(
                    entry.getId().toString(),
                    entry.getOccurredAt(),
                    entry.getOperation(),
                    entry.getObjectId(),
                    entry.getIdempotencyKey(),
                    entry.isReplayed(),
                    entry.getResponseStatus(),
                    entry.getFaultRuleId());
        }
    }

    @Schema(name = "DeliveryEntry", description = "One webhook send of an event of the label.")
    record DeliveryEntry(
            @JsonIgnore String id,
            @Schema(description = "When the send started.") Instant at,
            String eventId,
            EventType eventType,

            @Schema(description = "Counts every send of the event.")
            int tryNumber,

            @Schema(description = "null when failure is set.") @Nullable
            Short replyStatus,

            @Schema(
                    description = "Set when no reply came.",
                    allowableValues = {"timeout", "connection_error"})
            @Nullable
            String failure,

            @Schema(description = "The rule that changed the delivery of this event.") @Nullable
            UUID faultRuleId)
            implements Entry {}

    @Schema(description = "The objects of the label as they are now.")
    record JournalObjects(
            List<PaymentIntentState> paymentIntents, List<ChargeState> charges, List<RefundState> refunds) {}

    record PaymentIntentState(
            String id,

            @Schema(allowableValues = {"requires_payment_method", "requires_action", "succeeded", "canceled"})
            String status) {}

    record ChargeState(
            String id,
            String paymentIntent,

            @Schema(allowableValues = {"succeeded", "failed"})
            String status) {}

    record RefundState(
            String id,
            String paymentIntent,

            @Schema(allowableValues = {"pending", "succeeded", "failed"})
            String status) {}
}
