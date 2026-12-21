package com.commerce.orderprocessing.platform.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** {@code gracePeriod}: how long recovery leaves a new payment to the request that started it. */
@Validated
@ConfigurationProperties("commerce.order-processing.payment")
public record PaymentProperties(
        @NotNull @DurationMin(millis = 1) Duration gracePeriod,
        @NotNull @Valid StripeProperties stripe,
        @NotNull @DurationMin(millis = 1) Duration eventRetention) {}
