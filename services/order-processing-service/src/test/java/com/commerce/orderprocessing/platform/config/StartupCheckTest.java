package com.commerce.orderprocessing.platform.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.InstanceOfAssertFactories.STRING;

import com.commerce.orderprocessing.OrderProcessingApplication;
import java.time.Duration;
import org.assertj.core.util.Throwables;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.source.InvalidConfigurationPropertyValueException;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** Starts the settings of the real {@code application.yml}, with no database (lld.md, sections 8.3 and 12). */
class StartupCheckTest {

    private static final String PREFIX = "commerce.order-processing.";
    private static final String RETRY_POST = "sun.net.http.retryPost";

    private final ApplicationContextRunner withoutStripe = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withInitializer(new ProfileCheck())
            .withUserConfiguration(PlatformConfiguration.class)
            .withPropertyValues("ORDER_DB_URL=jdbc:postgresql://db/order_processing");

    private final ApplicationContextRunner production = withoutStripe.withPropertyValues(
            "spring.profiles.active=prod",
            "STRIPE_BASE_URL=https://api.stripe.com",
            "STRIPE_API_KEY=test-api-key",
            "STRIPE_WEBHOOK_SECRET=test-webhook-secret");

    @Test
    void theSettingsInTheRepositoryStart() {
        production.run(context -> {
            assertThat(context).hasNotFailed();
            PaymentProperties payment = context.getBean(PaymentProperties.class);
            assertThat(payment.gracePeriod()).isEqualTo(Duration.ofMinutes(2));
            assertThat(payment.stripe().payWorstCase()).isEqualTo(Duration.ofSeconds(47));
            assertThat(payment.stripe().recoverWorstCase()).isEqualTo(Duration.ofSeconds(40));
        });
    }

    @ParameterizedTest(name = "{0}={1}")
    @CsvSource(
            delimiter = '|',
            value = {
                // key wait <= lock wait < statement limit < network limit
                "checkout.key-wait | 3001ms",
                "payment.grace-period | 93999ms",
                "recovery.lease | 79999ms",
                // 5 min run + 2 min lease + 30 s delay: exactly the sum is still too short
                "recovery.stalled-after | 450s",
                "payment.stripe.base-url | http://api.stripe.com",
                "payment.stripe.base-url | api.stripe.com",
                "payment.stripe.pay-retry-wait.min | 1001ms"
            })
    void aWrongValueStopsTheStartAndNamesTheSetting(String setting, String value) {
        assertRefused(production.withPropertyValues(PREFIX + setting + "=" + value), PREFIX + setting);
    }

    /** Bean Validation names the group and the Java field, for example "recovery" and "delay". */
    @ParameterizedTest(name = "{0}={1}")
    @CsvSource({
        "checkout.key-wait, 0s, keyWait",
        "checkout.reservation-ttl, 0s, reservationTtl",
        "payment.stripe.pay-tries.confirm, 0, stripe.payTries.confirm",
        "recovery.delay, -1s, delay",
        "resolver.queue-capacity, 0, queueCapacity",
        "jobs.threads, 0, threads"
    })
    void aValueOutOfRangeStopsTheStartAndNamesTheField(String setting, String value, String field) {
        String group = PREFIX + setting.substring(0, setting.indexOf('.'));
        assertRefused(
                production.withPropertyValues(PREFIX + setting + "=" + value),
                "object '" + group + "' on field '" + field);
    }

    @ParameterizedTest
    @CsvSource({
        "payment.grace-period, 94s",
        "recovery.lease, 80s",
        "recovery.stalled-after, 451s",
        "checkout.key-wait, 3s"
    })
    void theLimitItselfIsAccepted(String setting, String value) {
        production
                .withPropertyValues(PREFIX + setting + "=" + value)
                .run(context -> assertThat(context).hasNotFailed());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "-c lock_timeout=5s -c statement_timeout=5s",
                "-c lock_timeout=0 -c statement_timeout=5s",
                "-c lock_timeout=3s -c statement_timeout=0",
                "-c statement_timeout=5s",
                "-c lock_timeout=3s",
                // PostgreSQL reads each of these as a new limit. The check must not skip a form that it does not know.
                "-c lock_timeout=3s -c statement_timeout=5s -c statement_timeout=1h",
                "-c lock_timeout=3s -c statement_timeout=5s --statement_timeout=0",
                "-c lock_timeout=3s -c statement_timeout=5s -c STATEMENT_TIMEOUT=0"
            })
    void aWrongLockOrStatementLimitStopsTheStart(String options) {
        String setting = "spring.datasource.hikari.data-source-properties.options";
        assertRefused(production.withPropertyValues(setting + "=" + options), setting);
    }

    @Test
    void aWrongNetworkLimitStopsTheStart() {
        String setting = "spring.datasource.hikari.data-source-properties.socketTimeout";
        assertRefused(production.withPropertyValues(setting + "=5"), setting);
        assertRefused(production.withPropertyValues(setting + "=0"), setting);
        assertRefused(production.withPropertyValues(setting + "="), setting);
    }

    /** The driver prefers a parameter of the URL, so it would replace our limits with no warning. */
    @ParameterizedTest
    @ValueSource(
            strings = {"?socketTimeout=2", "?connectTimeout=2&options=-c%20lock_timeout=0", "?options", "?options&a=b"})
    void aDatabaseUrlThatReplacesALimitStopsTheStart(String parameters) {
        assertRefused(
                production.withPropertyValues("ORDER_DB_URL=jdbc:postgresql://db/order_processing" + parameters),
                "spring.datasource.url");
    }

    @ParameterizedTest
    @CsvSource({"jdbc-url, jdbc:postgresql://other/db", "connection-init-sql, SET lock_timeout = 0"})
    void aPoolSettingThatGoesAroundTheCheckStopsTheStart(String name, String value) {
        String setting = "spring.datasource.hikari." + name;
        assertRefused(production.withPropertyValues(setting + "=" + value), setting);
    }

    /** Hikari reads 0 as "wait for ever". */
    @Test
    void aConnectionWaitWithNoLimitStopsTheStart() {
        String setting = "spring.datasource.hikari.connection-timeout";
        assertRefused(production.withPropertyValues(setting + "=0"), setting);
    }

    @Test
    void aMissingStripeUrlStopsTheStart() {
        assertRefused(
                withoutStripe.withPropertyValues("STRIPE_API_KEY=k", "STRIPE_WEBHOOK_SECRET=s"),
                PREFIX + "payment.stripe.base-url");
    }

    @ParameterizedTest
    @CsvSource({"STRIPE_API_KEY, payment.stripe.api-key", "STRIPE_WEBHOOK_SECRET, payment.stripe.webhook-secret"})
    void aMissingStripeSecretStopsTheStart(String variable, String setting) {
        String other = variable.equals("STRIPE_API_KEY") ? "STRIPE_WEBHOOK_SECRET" : "STRIPE_API_KEY";
        assertRefused(
                withoutStripe.withPropertyValues("STRIPE_BASE_URL=https://api.stripe.com", other + "=x"),
                PREFIX + setting);
    }

    @ParameterizedTest
    @CsvSource({"STRIPE_API_KEY, payment.stripe.api-key", "STRIPE_WEBHOOK_SECRET, payment.stripe.webhook-secret"})
    void aStripeSecretWithASpaceIsRefusedAndNotPrinted(String variable, String setting) {
        production
                .withPropertyValues(variable + "=real secret")
                .run(context -> assertThat(context)
                        .hasFailed()
                        .getFailure()
                        .hasStackTraceContaining(PREFIX + setting)
                        .extracting(Throwables::getStackTrace, STRING)
                        .doesNotContain("real secret"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"local", "test"})
    void aDeveloperProfileMayUseHttp(String profile) {
        withoutStripe
                .withPropertyValues(
                        "spring.profiles.active=" + profile,
                        "STRIPE_API_KEY=k",
                        "STRIPE_WEBHOOK_SECRET=s",
                        PREFIX + "payment.stripe.base-url=http://127.0.0.1:8084")
                .run(context -> assertThat(context).hasNotFailed());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "prod,dev-ui",
                "prod,fault-injection",
                "prd,dev-ui",
                "stg,fault-injection",
                // A developer profile does not make a production start safe.
                "prod,local,dev-ui",
                // With no profile that names the machine, the start counts as production.
                "dev-ui",
                "fault-injection",
                // Plain-text logs would hide the fields from the log collector.
                "prod,idea",
                "idea"
            })
    void aDevOrFaultProfileIsRefusedInProduction(String profiles) {
        assertRefused(production.withPropertyValues("spring.profiles.active=" + profiles), "spring.profiles.active");
    }

    /** The whole application with no other setting, so this also proves the entry in {@code spring.factories}. */
    @Test
    void theProfileIsCheckedBeforeEverythingElse() {
        assertThatThrownBy(() -> new SpringApplicationBuilder(OrderProcessingApplication.class)
                        .profiles("prod", "dev-ui")
                        .run())
                .isInstanceOf(InvalidConfigurationPropertyValueException.class)
                .hasMessageContaining("spring.profiles.active");
    }

    @ParameterizedTest
    @ValueSource(strings = {"dev-ui", "fault-injection", "idea"})
    void aDevOrFaultProfileStartsOnADeveloperMachine(String profile) {
        production
                .withPropertyValues("spring.profiles.active=local," + profile)
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void aJvmThatRepeatsAPostIsRefused() {
        String before = System.getProperty(RETRY_POST);
        try {
            System.clearProperty(RETRY_POST);
            assertRefused(production, RETRY_POST);
            System.setProperty(RETRY_POST, "true");
            assertRefused(production, RETRY_POST);
        } finally {
            System.setProperty(RETRY_POST, before);
        }
    }

    @Test
    void theSettingsDoNotPrintTheSecrets() {
        production.run(
                context -> assertThat(context.getBean(PaymentProperties.class).toString())
                        .doesNotContain("test-api-key", "test-webhook-secret"));
    }

    /** The whole application, with a database address where nothing listens. */
    @Test
    void theSettingsAreCheckedBeforeTheDatabase() {
        assertThatThrownBy(() -> new SpringApplicationBuilder(OrderProcessingApplication.class)
                        .web(WebApplicationType.NONE)
                        .profiles("test")
                        .run(
                                "--ORDER_DB_URL=jdbc:postgresql://127.0.0.1:1/none",
                                "--ORDER_DB_USER=none",
                                "--ORDER_DB_PASSWORD=none",
                                "--" + PREFIX + "recovery.lease=1s"))
                .hasStackTraceContaining(PREFIX + "recovery.lease");
    }

    private static void assertRefused(ApplicationContextRunner runner, String setting) {
        runner.run(context -> assertThat(context).hasFailed().getFailure().hasStackTraceContaining(setting));
    }
}
