package com.commerce.stripemock.webhook;

import com.fasterxml.jackson.annotation.JsonValue;
import jakarta.persistence.EnumeratedValue;

public enum EventType {
    PAYMENT_INTENT_SUCCEEDED("payment_intent.succeeded"),
    PAYMENT_INTENT_PAYMENT_FAILED("payment_intent.payment_failed");

    @EnumeratedValue
    @JsonValue
    final String value;

    EventType(String value) {
        this.value = value;
    }
}
