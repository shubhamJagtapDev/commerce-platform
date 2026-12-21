package com.commerce.orderprocessing.platform.config;

import java.time.Duration;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.source.InvalidConfigurationPropertyValueException;
import org.springframework.core.env.Environment;

/**
 * Refuses a start with unsafe settings, and names the setting (lld.md, section 8.3).
 *
 * <p>Every {@code DataSource} depends on this bean ({@link PlatformConfiguration}), so a wrong setting stops the start
 * before the first database connection and before a migration.
 */
class StartupCheck {

    private static final String PREFIX = "commerce.order-processing.";
    private static final String RETRY_POST = "sun.net.http.retryPost";
    private static final String DATABASE_URL = "spring.datasource.url";
    private static final String POOL = "spring.datasource.hikari.";

    /** The driver prefers these URL parameters to the limits in the pool settings. */
    private static final Pattern LIMIT_IN_URL = Pattern.compile("[?&](socketTimeout|options)(=|&|$)");

    StartupCheck(
            Environment environment,
            CheckoutProperties checkout,
            PaymentProperties payment,
            RecoveryProperties recovery) {
        checkStripeUrl(payment.stripe(), ProfileCheck.isDeveloperMachine(environment));
        checkSecret(PREFIX + "payment.stripe.api-key", payment.stripe().apiKey());
        checkSecret(PREFIX + "payment.stripe.webhook-secret", payment.stripe().webhookSecret());
        checkRetryWait(payment.stripe().payRetryWait());
        checkRetryPost();
        checkDatabaseLimits(environment, checkout.keyWait());
        checkTimeBudget(payment, recovery);
    }

    private static void checkStripeUrl(StripeProperties stripe, boolean developerMachine) {
        String setting = PREFIX + "payment.stripe.base-url";
        if (stripe.baseUrl().getHost() == null) {
            throw refused(setting, stripe.baseUrl(), "It is missing, or it is not a full URL. Set STRIPE_BASE_URL.");
        }
        if (!developerMachine && !"https".equals(stripe.baseUrl().getScheme())) {
            throw refused(setting, stripe.baseUrl(), "It must use https, except in the profiles local and test.");
        }
    }

    /** Spring binds a missing variable as the text "${NAME}", so a check for an empty value alone would accept it. */
    private static void checkSecret(String setting, String value) {
        if (value.startsWith("${") || value.isBlank() || value.chars().anyMatch(Character::isWhitespace)) {
            throw refusedWithoutValue(setting, "It is missing, or it contains a space.");
        }
    }

    private static void checkRetryWait(StripeProperties.RetryWait wait) {
        if (wait.min().compareTo(wait.max()) > 0) {
            throw refused(
                    PREFIX + "payment.stripe.pay-retry-wait.min",
                    wait.min(),
                    "It must not be more than pay-retry-wait.max (" + wait.max() + ").");
        }
    }

    /** Only the system property changes the JDK. The same name in a configuration file has no effect. */
    private static void checkRetryPost() {
        String value = System.getProperty(RETRY_POST);
        if (!"false".equals(value)) {
            throw refused(
                    RETRY_POST,
                    value,
                    "Start Java with -D" + RETRY_POST + "=false. If not, the JDK can send"
                            + " one payment request two times.");
        }
    }

    private static void checkDatabaseLimits(Environment environment, Duration keyWait) {
        String url = environment.getProperty(DATABASE_URL, "");
        if (LIMIT_IN_URL.matcher(url).find()) {
            throw refusedWithoutValue(
                    DATABASE_URL,
                    "It must not set socketTimeout or options. They replace the limits in " + DatabaseLimits.OPTIONS
                            + " and " + DatabaseLimits.SOCKET_TIMEOUT + ".");
        }
        // Each of these replaces the checked URL or the checked limits.
        for (String setting : List.of(POOL + "jdbc-url", POOL + "connection-init-sql")) {
            if (environment.containsProperty(setting)) {
                throw refusedWithoutValue(
                        setting, "Remove it. Use " + DATABASE_URL + " and " + DatabaseLimits.OPTIONS + ".");
            }
        }
        String connectionWait = POOL + "connection-timeout";
        if (environment.getProperty(connectionWait, Long.class, 0L) <= 0) {
            throw refused(
                    connectionWait, environment.getProperty(connectionWait), "0 means no limit. Use milliseconds.");
        }
        DatabaseLimits limits = DatabaseLimits.from(environment);
        if (limits.lockWait().isZero() || limits.lockWait().compareTo(limits.statement()) >= 0) {
            throw refused(
                    DatabaseLimits.OPTIONS,
                    "lock_timeout=" + limits.lockWait() + ", statement_timeout=" + limits.statement(),
                    "lock_timeout must be more than 0 and less than statement_timeout.");
        }
        if (keyWait.compareTo(limits.lockWait()) > 0) {
            throw refused(
                    PREFIX + "checkout.key-wait",
                    keyWait,
                    "It must not be more than lock_timeout (" + limits.lockWait() + ").");
        }
        if (limits.statement().compareTo(limits.network()) >= 0) {
            throw refused(
                    DatabaseLimits.SOCKET_TIMEOUT,
                    limits.network(),
                    "It must be more than statement_timeout (" + limits.statement() + ").");
        }
    }

    private static void checkTimeBudget(PaymentProperties payment, RecoveryProperties recovery) {
        Duration minimumGrace = payment.stripe().payWorstCase().multipliedBy(2);
        if (payment.gracePeriod().compareTo(minimumGrace) < 0) {
            throw refused(
                    PREFIX + "payment.grace-period",
                    payment.gracePeriod(),
                    "It must be at least " + minimumGrace + ": two times the longest Pay.");
        }
        Duration minimumLease = payment.stripe().recoverWorstCase().multipliedBy(2);
        if (recovery.lease().compareTo(minimumLease) < 0) {
            throw refused(
                    PREFIX + "recovery.lease",
                    recovery.lease(),
                    "It must be at least " + minimumLease + ": two times the longest recovery of one order.");
        }
        Duration longestQuietTime = recovery.maxRunTime().plus(recovery.lease()).plus(recovery.delay());
        if (recovery.stalledAfter().compareTo(longestQuietTime) <= 0) {
            throw refused(
                    PREFIX + "recovery.stalled-after",
                    recovery.stalledAfter(),
                    "It must be more than max-run-time + lease + delay (" + longestQuietTime + ").");
        }
    }

    /**
     * For a setting that can hold a secret. Spring's report of an {@code InvalidConfigurationPropertyValueException}
     * prints the values of the setting, so this one is a plain exception.
     */
    private static IllegalStateException refusedWithoutValue(String setting, String reason) {
        return new IllegalStateException("Invalid setting " + setting + ": " + reason);
    }

    private static InvalidConfigurationPropertyValueException refused(
            String setting, @Nullable Object value, String reason) {
        return new InvalidConfigurationPropertyValueException(setting, value, reason);
    }
}
