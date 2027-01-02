package com.commerce.stripemock.webhook;

import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatusCode;

/** The end of one webhook send request. Exactly one of {@code status} and {@code failure} is set. */
public record WebhookSendResult(
        @Nullable Integer status, @Nullable WebhookSendFailure failure, Instant attemptedAt) {

    static WebhookSendResult replied(int status, Instant attemptedAt) {
        return new WebhookSendResult(status, null, attemptedAt);
    }

    static WebhookSendResult noReply(WebhookSendFailure failure, Instant attemptedAt) {
        return new WebhookSendResult(null, failure, attemptedAt);
    }

    public boolean delivered() {
        return status != null && HttpStatusCode.valueOf(status).is2xxSuccessful();
    }

    /** For the log: {@code 500}, or {@code timeout}. */
    String text() {
        return failure != null ? failure.value : String.valueOf(status);
    }
}
