package com.commerce.orderprocessing.platform.config;

import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** {@code delay} is the pause between two runs. {@code lease} is how long one run owns an order. */
@Validated
@ConfigurationProperties("commerce.order-processing.recovery")
public record RecoveryProperties(
        @NotNull @DurationMin(millis = 1) Duration delay,
        @NotNull @DurationMin(millis = 1) Duration lease,
        @NotNull @DurationMin(millis = 1) Duration maxRunTime,
        @NotNull @DurationMin(millis = 1) Duration stalledAfter,
        @NotNull @DurationMin(millis = 1) Duration unresolvedAlertAfter,
        @NotNull @DurationMin(millis = 1) Duration overdueAlertAfter) {}
