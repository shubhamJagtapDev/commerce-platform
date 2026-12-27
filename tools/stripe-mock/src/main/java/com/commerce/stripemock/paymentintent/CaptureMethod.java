package com.commerce.stripemock.paymentintent;

import com.fasterxml.jackson.annotation.JsonValue;
import jakarta.persistence.EnumeratedValue;

enum CaptureMethod {
    AUTOMATIC("automatic"),
    AUTOMATIC_ASYNC("automatic_async");

    @EnumeratedValue
    @JsonValue
    final String value;

    CaptureMethod(String value) {
        this.value = value;
    }
}
