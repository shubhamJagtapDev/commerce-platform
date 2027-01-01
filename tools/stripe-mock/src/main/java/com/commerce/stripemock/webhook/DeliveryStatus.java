package com.commerce.stripemock.webhook;

import jakarta.persistence.EnumeratedValue;

/** The database uses the lower-case value. Only {@code PENDING} has a next attempt. */
enum DeliveryStatus {
    PENDING("pending"),
    DELIVERED("delivered"),
    FAILED("failed");

    @EnumeratedValue
    final String value;

    DeliveryStatus(String value) {
        this.value = value;
    }
}
