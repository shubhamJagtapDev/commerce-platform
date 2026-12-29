package com.commerce.stripemock.webhook;

import com.fasterxml.jackson.annotation.JsonValue;
import jakarta.persistence.EnumeratedValue;

public enum EventType {
    PAYMENT_INTENT_SUCCEEDED("payment_intent.succeeded");

    @EnumeratedValue
    @JsonValue
    final String value;

    EventType(String value) {
        this.value = value;
    }
}
