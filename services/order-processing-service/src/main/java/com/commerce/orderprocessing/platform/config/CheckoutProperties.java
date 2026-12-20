package com.commerce.orderprocessing.platform.config;

import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** {@code keyWait}: how long a checkout waits for another checkout with the same key. */
@Validated
@ConfigurationProperties("commerce.order-processing.checkout")
public record CheckoutProperties(
        @NotNull @DurationMin(millis = 1) Duration reservationTtl,
        @NotNull @DurationMin(millis = 1) Duration keyWait,
        @NotNull @DurationMin(millis = 1) Duration requestRetention) {}
