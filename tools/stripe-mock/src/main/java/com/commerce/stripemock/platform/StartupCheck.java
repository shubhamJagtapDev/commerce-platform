package com.commerce.stripemock.platform;

import java.time.Duration;
import org.springframework.boot.context.properties.source.InvalidConfigurationPropertyValueException;

/**
 * Refuses a start with unsafe settings, and names the setting (lld.md, sections 10.1 and 11.1).
 *
 * <p>Every {@code DataSource} depends on this bean ({@link PlatformConfiguration}), so a wrong setting stops the start
 * before the first database connection and before a migration.
 */
class StartupCheck {

    private static final String PREFIX = "stripe-mock.webhook.";

    StartupCheck(StripeMockProperties properties) {
        StripeMockProperties.Webhook webhook = properties.webhook();
        if (webhook.retryBackoff().isEmpty()) {
            throw new InvalidConfigurationPropertyValueException(
                    PREFIX + "retry-backoff", webhook.retryBackoff(), "It needs one wait or more.");
        }
        Duration longestSend = webhook.connectTimeout().plus(webhook.replyTimeout());
        if (webhook.lease().compareTo(longestSend) <= 0) {
            throw new InvalidConfigurationPropertyValueException(
                    PREFIX + "lease",
                    webhook.lease(),
                    "It must be longer than connect-timeout + reply-timeout (" + longestSend + ").");
        }
    }
}
