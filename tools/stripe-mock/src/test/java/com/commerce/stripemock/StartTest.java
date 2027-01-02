package com.commerce.stripemock;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Starts the real application on a real PostgreSQL. */
class StartTest {

    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static ConfigurableApplicationContext application;

    @BeforeAll
    static void start() {
        application = run("test");
    }

    @AfterAll
    static void stop() {
        application.close();
    }

    @Test
    void underLocalItStartsAndListensOnThisMachineOnly() {
        try (ConfigurableApplicationContext local = run("local")) {
            assertThat(local.getEnvironment().getProperty("server.address")).isEqualTo("127.0.0.1");
        }
    }

    @Test
    void flywayCreatesTheSchema() {
        JdbcClient jdbc = application.getBean(JdbcClient.class);

        List<String> tables = jdbc.sql("select tablename from pg_tables where schemaname = 'stripe_mock'")
                .query(String.class)
                .list();

        assertThat(tables)
                .containsExactlyInAnyOrder(
                        "flyway_schema_history",
                        "payment_intent",
                        "idempotency_record",
                        "charge",
                        "event",
                        "refund",
                        "webhook_delivery",
                        "fault_rule",
                        "journal_entry");
    }

    @Test
    void readinessIsUp() throws Exception {
        HttpResponse<String> response = get("/actuator/health/readiness");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"status\":\"UP\"");
    }

    @ParameterizedTest
    @ValueSource(strings = {"info", "env", "beans", "metrics", "prometheus", "flyway", "shutdown"})
    void onlyHealthIsExposed(String endpoint) throws Exception {
        assertThat(get("/actuator/" + endpoint).statusCode()).isEqualTo(404);
    }

    private static ConfigurableApplicationContext run(String profile) {
        return new SpringApplicationBuilder(StripeMockApplication.class).run(StripeMockDatabase.arguments(profile));
    }

    private static HttpResponse<String> get(String path) throws IOException, InterruptedException {
        int port = Objects.requireNonNull(((WebServerApplicationContext) application).getWebServer())
                .getPort();
        URI address = URI.create("http://127.0.0.1:" + port + path);
        return HTTP.send(HttpRequest.newBuilder(address).build(), HttpResponse.BodyHandlers.ofString());
    }
}
