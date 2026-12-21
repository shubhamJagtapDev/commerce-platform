package com.commerce.orderprocessing.platform.config;

import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** The bounded pool that checks a payment at once after a webhook. */
@Validated
@ConfigurationProperties("commerce.order-processing.resolver")
public record ResolverProperties(
        @Positive int threads, @Positive int queueCapacity) {}
