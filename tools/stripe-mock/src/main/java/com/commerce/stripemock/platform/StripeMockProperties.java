package com.commerce.stripemock.platform;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** All keys under {@code stripe-mock} (lld.md, section 12). */
@Validated
@ConfigurationProperties("stripe-mock")
public record StripeMockProperties(
        @NotBlank String apiKey,
        @NotNull @Valid Webhook webhook,
        @NotNull @Valid Refund refund,
        @NotNull @Valid Idempotency idempotency,
        @NotNull @Valid Amount amount) {

    /** {@code retryBackoff}: its length is the number of retries. */
    public record Webhook(
            @NotNull URI url,
            @NotBlank String signingSecret,
            @NotNull List<@NotNull @DurationMin(millis = 1) Duration> retryBackoff,
            @NotNull @DurationMin(millis = 1) Duration connectTimeout,
            @NotNull @DurationMin(millis = 1) Duration replyTimeout,
            @NotNull @DurationMin(millis = 1) Duration lease,
            @NotNull @DurationMin(millis = 1) Duration pollInterval) {

        /** Without the signing secret. */
        @Override
        public String toString() {
            return "Webhook[url=" + url + ", retryBackoff=" + retryBackoff + ", connectTimeout=" + connectTimeout
                    + ", replyTimeout=" + replyTimeout + ", lease=" + lease + ", pollInterval=" + pollInterval + "]";
        }
    }

    public record Refund(
            @NotNull @DurationMin(millis = 1) Duration failDelay,
            @NotNull @DurationMin(millis = 1) Duration pendingSettleDelay,
            @NotNull @DurationMin(millis = 1) Duration timerInterval) {}

    public record Idempotency(
            @NotNull @DurationMin(millis = 1) Duration retention,
            @NotNull @DurationMin(millis = 1) Duration cleanupInterval) {}

    public record Amount(@Positive long minimumMinor) {}

    /** Without the API key. */
    @Override
    public String toString() {
        return "StripeMockProperties[webhook=" + webhook + ", refund=" + refund + ", idempotency=" + idempotency
                + ", amount=" + amount + "]";
    }
}
