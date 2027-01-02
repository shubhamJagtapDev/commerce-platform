package com.commerce.stripemock.control;

import com.fasterxml.jackson.annotation.JsonValue;
import jakarta.persistence.EnumeratedValue;

/** When a {@code delay} of a /v1 call waits: before the work, or between its commit and the reply. */
enum FaultPhase {
    BEFORE_PROCESSING("before_processing"),
    AFTER_PROCESSING("after_processing");

    @EnumeratedValue
    @JsonValue
    final String value;

    FaultPhase(String value) {
        this.value = value;
    }
}
