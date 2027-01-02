package com.commerce.stripemock.control;

import com.fasterxml.jackson.annotation.JsonValue;
import jakarta.persistence.EnumeratedValue;

enum FaultActionType {
    DELAY("delay"),
    ERROR("error"),
    DROP("drop"),
    DUPLICATE("duplicate");

    @EnumeratedValue
    @JsonValue
    final String value;

    FaultActionType(String value) {
        this.value = value;
    }

    boolean isAllowedFor(FaultOperation operation) {
        return switch (this) {
            case DELAY -> true;
            case ERROR -> !operation.isWebhook();
            case DROP, DUPLICATE -> operation.isWebhook();
        };
    }
}
