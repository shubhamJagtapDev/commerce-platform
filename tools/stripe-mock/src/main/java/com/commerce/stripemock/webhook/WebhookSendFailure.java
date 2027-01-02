package com.commerce.stripemock.webhook;

import jakarta.persistence.EnumeratedValue;

/** Why a webhook send request got no response. The database uses the lower-case value. */
public enum WebhookSendFailure {
    TIMEOUT("timeout"),
    CONNECTION_ERROR("connection_error");

    @EnumeratedValue
    final String value;

    WebhookSendFailure(String value) {
        this.value = value;
    }
}
