package com.commerce.orderprocessing.platform.config;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** The timer jobs and the cleanup batches. */
@Validated
@ConfigurationProperties("commerce.order-processing.jobs")
public record JobsProperties(
        @Positive int threads,
        @NotNull @DurationMin(millis = 1) Duration cleanupInterval,
        @Positive int cleanupBatchSize) {}
