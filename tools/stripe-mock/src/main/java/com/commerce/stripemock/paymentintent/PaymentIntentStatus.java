package com.commerce.stripemock.paymentintent;

import com.fasterxml.jackson.annotation.JsonValue;
import jakarta.persistence.EnumeratedValue;

/** The database and the reply both use the lower-case value. */
enum PaymentIntentStatus {
    REQUIRES_PAYMENT_METHOD("requires_payment_method"),
    REQUIRES_ACTION("requires_action"),
    SUCCEEDED("succeeded"),
    CANCELED("canceled");

    @EnumeratedValue
    @JsonValue
    final String value;

    PaymentIntentStatus(String value) {
        this.value = value;
    }
}
