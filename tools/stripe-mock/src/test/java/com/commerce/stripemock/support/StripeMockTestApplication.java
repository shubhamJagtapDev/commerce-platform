package com.commerce.stripemock.support;

import com.commerce.stripemock.StripeMockApplication;
import com.commerce.stripemock.StripeMockDatabase;
import com.stripe.StripeClient;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * stripe-mock as a phase 1 test needs it (spec.md, section 7): a real PostgreSQL, a free port, a webhook receiver and
 * the real {@code stripe-java} client.
 */
public final class StripeMockTestApplication implements AutoCloseable {

    private final ConfigurableApplicationContext context;
    private final WebhookReceiver receiver;
    private final StripeClient client;

    private StripeMockTestApplication(ConfigurableApplicationContext context, WebhookReceiver receiver) {
        this.context = context;
        this.receiver = receiver;
        this.client = StripeClient.builder()
                .setApiKey(property("stripe-mock.api-key"))
                .setApiBase(url("").toString())
                // One call of a test is one request.
                .setMaxNetworkRetries(0)
                // Milliseconds. The defaults of the SDK are 30 s and 80 s: too long for a test that hangs.
                .setConnectTimeout(2_000)
                .setReadTimeout(10_000)
                .build();
    }

    /**
     * Starts stripe-mock with the profile {@code test}. A test changes a key with an argument such as
     * {@code --stripe-mock.refund.fail-delay=200ms} (lld.md, section 14). The receiver already has the webhook URL.
     */
    public static StripeMockTestApplication start(String... overrides) {
        return start(new SpringApplication(StripeMockApplication.class), overrides);
    }

    /** Starts stripe-mock with {@code stub} in place of its own bean of this type (lld.md, section 14, hook tests). */
    public static <T> StripeMockTestApplication startWith(Class<T> type, T stub, String... overrides) {
        SpringApplication application = new SpringApplication(StripeMockApplication.class);
        application.addInitializers(context -> ((GenericApplicationContext) context)
                .registerBean("stub", type, () -> stub, definition -> definition.setPrimary(true)));
        return start(application, overrides);
    }

    private static StripeMockTestApplication start(SpringApplication application, String... overrides) {
        WebhookReceiver receiver = WebhookReceiver.start();
        try {
            ConfigurableApplicationContext context = application.run(arguments(receiver, overrides));
            try {
                return new StripeMockTestApplication(context, receiver);
            } catch (RuntimeException exception) {
                context.close();
                throw exception;
            }
        } catch (RuntimeException exception) {
            receiver.close();
            throw exception;
        }
    }

    /** One argument for each key. Spring joins two arguments of one key with a comma, so the override replaces. */
    private static String[] arguments(WebhookReceiver receiver, String[] overrides) {
        Map<String, String> byKey = new LinkedHashMap<>();
        Stream.of(
                        StripeMockDatabase.arguments("test"),
                        new String[] {"--stripe-mock.webhook.url=" + receiver.url()},
                        overrides)
                .flatMap(Stream::of)
                .forEach(argument -> byKey.put(argument.substring(0, argument.indexOf('=')), argument));
        return byKey.values().toArray(String[]::new);
    }

    public StripeClient client() {
        return client;
    }

    /** For a test that reads a table of schema.md. */
    public JdbcClient jdbc() {
        return context.getBean(JdbcClient.class);
    }

    /** For a test that needs its own open transaction. */
    DataSource dataSource() {
        return context.getBean(DataSource.class);
    }

    public WebhookReceiver receiver() {
        return receiver;
    }

    /** The address of a path of stripe-mock, also for a request that the SDK cannot send. */
    public URI url(String path) {
        int port = Objects.requireNonNull(((WebServerApplicationContext) context).getWebServer())
                .getPort();
        return URI.create("http://127.0.0.1:" + port + path);
    }

    /** The value of a configuration key of the running application. */
    public String property(String key) {
        return context.getEnvironment().getRequiredProperty(key);
    }

    @Override
    public void close() {
        try (receiver) {
            context.close();
        }
    }
}
