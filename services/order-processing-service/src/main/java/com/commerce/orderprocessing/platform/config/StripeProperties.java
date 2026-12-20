package com.commerce.orderprocessing.platform.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import java.net.URI;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMin;

/** The part {@code payment.stripe}: the address, the secrets and the time limits of each provider call. */
public record StripeProperties(
        @NotNull URI baseUrl,
        @NotNull @Pattern(regexp = SET, message = NOT_SET) String apiKey,
        @NotNull @Pattern(regexp = SET, message = NOT_SET) String webhookSecret,
        @NotNull @DurationMin(millis = 1) Duration webhookTolerance,
        @NotNull @DurationMin(millis = 1) Duration connectTimeout,
        @NotNull @Valid ReplyTimeout replyTimeout,
        @NotNull @Valid PayTries payTries,
        @NotNull @Valid RetryWait payRetryWait) {

    /** Spring binds a missing variable as the text "${NAME}", so "not blank" alone would accept it. */
    private static final String SET = "(?!\\$\\{)\\S+";

    private static final String NOT_SET = "is missing";

    public record ReplyTimeout(
            @NotNull @DurationMin(millis = 1) Duration create,
            @NotNull @DurationMin(millis = 1) Duration confirm,
            @NotNull @DurationMin(millis = 1) Duration cancel,
            @NotNull @DurationMin(millis = 1) Duration retrieve,
            @NotNull @DurationMin(millis = 1) Duration refund) {}

    /** The total number of calls, with the first one. */
    public record PayTries(@Positive int create, @Positive int confirm) {}

    public record RetryWait(
            @NotNull @DurationMin(millis = 1) Duration min,
            @NotNull @DurationMin(millis = 1) Duration max) {

        @AssertTrue(message = "min must not be more than max")
        public boolean isOrdered() {
            return min.compareTo(max) <= 0;
        }
    }

    /** The longest time that Pay can spend in provider calls: all tries, the waits between them, and the cancel. */
    public Duration payWorstCase() {
        int waits = payTries.create() - 1 + payTries.confirm() - 1;
        return call(replyTimeout.create())
                .multipliedBy(payTries.create())
                .plus(call(replyTimeout.confirm()).multipliedBy(payTries.confirm()))
                .plus(call(replyTimeout.cancel()))
                .plus(payRetryWait.max().multipliedBy(waits));
    }

    /** The longest time that one recovery can spend in provider calls. It sends each call one time. */
    public Duration recoverWorstCase() {
        return call(replyTimeout.create())
                .plus(call(replyTimeout.retrieve()))
                .plus(call(replyTimeout.cancel()))
                .plus(call(replyTimeout.refund()))
                .plus(call(replyTimeout.retrieve()));
    }

    private Duration call(Duration replyTimeout) {
        return connectTimeout.plus(replyTimeout);
    }

    /** Without the two secrets. */
    @Override
    public String toString() {
        return "StripeProperties[baseUrl=" + baseUrl + ", connectTimeout=" + connectTimeout + ", replyTimeout="
                + replyTimeout + ", payTries=" + payTries + ", payRetryWait=" + payRetryWait + "]";
    }
}
