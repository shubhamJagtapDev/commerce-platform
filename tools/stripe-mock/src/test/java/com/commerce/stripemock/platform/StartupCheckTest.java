package com.commerce.stripemock.platform;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class StartupCheckTest {

    private final ApplicationContextRunner application = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(PlatformConfiguration.class);

    @ParameterizedTest(name = "{0}={1}")
    @CsvSource(
            delimiter = '|',
            value = {
                "webhook.retry-backoff | ''",
                // connect 2s + reply 10s: exactly the sum is still too short
                "webhook.lease | 12s",
                "webhook.reply-timeout | 13s"
            })
    void anUnsafeSettingStopsTheStartAndNamesIt(String setting, String value) {
        String named = setting.equals("webhook.reply-timeout") ? "webhook.lease" : setting;

        application
                .withPropertyValues("stripe-mock." + setting + "=" + value)
                .run(context -> assertThat(context).getFailure().hasStackTraceContaining("stripe-mock." + named));
    }

    @ParameterizedTest(name = "{0}={1}")
    @CsvSource({"webhook.lease, 12001ms", "webhook.retry-backoff, 100ms"})
    void theSmallestSafeSettingStarts(String setting, String value) {
        application
                .withPropertyValues("stripe-mock." + setting + "=" + value)
                .run(context -> assertThat(context).hasNotFailed());
    }
}
