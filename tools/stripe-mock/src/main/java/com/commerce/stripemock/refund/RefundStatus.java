package com.commerce.stripemock.refund;

import com.fasterxml.jackson.annotation.JsonValue;
import jakarta.persistence.EnumeratedValue;

/** The database and the reply both use the lower-case value. */
enum RefundStatus {
    PENDING("pending"),
    SUCCEEDED("succeeded"),
    FAILED("failed");

    @EnumeratedValue
    @JsonValue
    final String value;

    RefundStatus(String value) {
        this.value = value;
    }
}
