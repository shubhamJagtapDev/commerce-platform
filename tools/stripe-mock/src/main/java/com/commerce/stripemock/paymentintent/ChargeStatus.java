package com.commerce.stripemock.paymentintent;

import jakarta.persistence.EnumeratedValue;

enum ChargeStatus {
    SUCCEEDED("succeeded"),
    FAILED("failed");

    @EnumeratedValue
    final String value;

    ChargeStatus(String value) {
        this.value = value;
    }
}
