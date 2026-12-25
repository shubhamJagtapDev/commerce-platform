package com.commerce.stripemock.platform;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/** Starts the settings of the real {@code application.yml}, with no database (lld.md, sections 11 and 12). */
class ConfigurationTest {

    private final ApplicationContextRunner application = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(PlatformConfiguration.class)
            .withPropertyValues(
                    "STRIPE_MOCK_DB_URL=jdbc:postgresql://db/stripe_mock",
                    "STRIPE_MOCK_DB_USER=user",
                    "STRIPE_MOCK_DB_PASSWORD=password");

    @Test
    void eachKeyHasTheDefaultOfTheDesign() {
        application.run(context -> {
            assertThat(context).hasNotFailed();
            StripeMockProperties properties = context.getBean(StripeMockProperties.class);

            assertThat(properties.apiKey()).isEqualTo("sk_test_stripe_mock");
            assertThat(properties.webhook())
                    .isEqualTo(new StripeMockProperties.Webhook(
                            URI.create("http://localhost:8083/webhooks/stripe"),
                            "whsec_stripe_mock_local",
                            List.of(Duration.ofSeconds(1), Duration.ofSeconds(5), Duration.ofSeconds(25)),
                            Duration.ofSeconds(2),
                            Duration.ofSeconds(10),
                            Duration.ofSeconds(15),
                            Duration.ofMillis(200)));
            assertThat(properties.refund())
                    .isEqualTo(new StripeMockProperties.Refund(
                            Duration.ofSeconds(10), Duration.ofSeconds(10), Duration.ofSeconds(1)));
            assertThat(properties.idempotency())
                    .isEqualTo(new StripeMockProperties.Idempotency(Duration.ofHours(24), Duration.ofHours(1)));
            assertThat(properties.amount()).isEqualTo(new StripeMockProperties.Amount(50));
        });
    }

    @ParameterizedTest(name = "{0}={1}")
    @CsvSource(
            delimiter = '|',
            value = {
                "spring.threads.virtual.enabled | true",
                "spring.lifecycle.timeout-per-shutdown-phase | 2s",
                "spring.jpa.open-in-view | false",
                "spring.jpa.hibernate.ddl-auto | validate",
                "spring.datasource.hikari.maximum-pool-size | 10",
                "spring.datasource.hikari.connection-timeout | 2000",
                "spring.datasource.hikari.data-source-properties.options | -c lock_timeout=3s -c statement_timeout=5s",
                "spring.datasource.hikari.data-source-properties.socketTimeout | 10",
                "spring.flyway.default-schema | stripe_mock",
                "server.port | 8084"
            })
    void eachSpringKeyHasTheDefaultOfTheDesign(String key, String value) {
        application.run(
                context -> assertThat(context.getEnvironment().getProperty(key)).isEqualTo(value));
    }

    /** The order service reads the same two variables from {@code .env}. Both must hold the same key and secret. */
    @Test
    void theLocalProfileTakesTheKeyAndTheSigningSecretOfTheOrderService() {
        application
                .withPropertyValues(
                        "spring.profiles.active=local",
                        "STRIPE_API_KEY=key-of-the-order-service",
                        "STRIPE_WEBHOOK_SECRET=secret-of-the-order-service")
                .run(context -> {
                    StripeMockProperties properties = context.getBean(StripeMockProperties.class);

                    assertThat(properties.apiKey()).isEqualTo("key-of-the-order-service");
                    assertThat(properties.webhook().signingSecret()).isEqualTo("secret-of-the-order-service");
                });
    }

    @Test
    void theJobsHaveThreeThreadsOfTheirOwn() {
        application.run(context -> {
            ThreadPoolTaskScheduler scheduler = context.getBean("taskScheduler", ThreadPoolTaskScheduler.class);

            assertThat(scheduler.getScheduledThreadPoolExecutor().getCorePoolSize())
                    .isEqualTo(3);
            assertThat(scheduler.getThreadNamePrefix()).isEqualTo("stripe-mock-jobs-");
        });
    }
}
