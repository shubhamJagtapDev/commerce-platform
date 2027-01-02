package com.commerce.stripemock.control;

import com.commerce.stripemock.stripeapi.Operation;
import com.fasterxml.jackson.annotation.JsonValue;
import jakarta.persistence.EnumeratedValue;

/** What a fault rule can act on: a /v1 call, or the delivery of an event. The column {@code operation} has the same list. */
enum FaultOperation {
    PAYMENT_INTENT_CREATE("payment_intent.create"),
    PAYMENT_INTENT_CONFIRM("payment_intent.confirm"),
    PAYMENT_INTENT_RETRIEVE("payment_intent.retrieve"),
    PAYMENT_INTENT_CANCEL("payment_intent.cancel"),
    REFUND_CREATE("refund.create"),
    REFUND_RETRIEVE("refund.retrieve"),
    REFUND_LIST("refund.list"),
    WEBHOOK_PAYMENT_INTENT_SUCCEEDED("webhook.payment_intent.succeeded"),
    WEBHOOK_PAYMENT_INTENT_PAYMENT_FAILED("webhook.payment_intent.payment_failed"),
    WEBHOOK_PAYMENT_INTENT_CANCELED("webhook.payment_intent.canceled"),
    WEBHOOK_REFUND_CREATED("webhook.refund.created"),
    WEBHOOK_REFUND_UPDATED("webhook.refund.updated"),
    WEBHOOK_REFUND_FAILED("webhook.refund.failed");

    @EnumeratedValue
    @JsonValue
    final String value;

    FaultOperation(String value) {
        this.value = value;
    }

    /** Each {@link Operation} has a constant of the same name here. */
    static FaultOperation of(Operation operation) {
        return valueOf(operation.name());
    }

    boolean isWebhook() {
        return value.startsWith("webhook.");
    }
}
