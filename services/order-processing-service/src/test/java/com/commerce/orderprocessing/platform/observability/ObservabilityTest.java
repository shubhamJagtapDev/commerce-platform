package com.commerce.orderprocessing.platform.observability;

import static org.assertj.core.api.Assertions.assertThat;

import com.commerce.orderprocessing.platform.PlatformDatabaseTest;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The logs and metrics of the running service (lld.md, section 14). */
@ExtendWith(OutputCaptureExtension.class)
class ObservabilityTest extends PlatformDatabaseTest {

    private static final Logger LOG = LoggerFactory.getLogger(ObservabilityTest.class);

    @Autowired
    private MeterRegistry registry;

    @LocalServerPort
    private int port;

    @Test
    void aLogLineIsJsonWithTheFieldsOfTheUseCase(CapturedOutput output) {
        try (var order = LogContext.with(LogField.ORDER_ID, "order-1");
                var attempt = LogContext.with(LogField.PAYMENT_ATTEMPT_ID, "attempt-1");
                var key = LogContext.with(LogField.CHECKOUT_KEY, "a \"quoted\"\nkey")) {
            LOG.info("inside the use case");
        }
        LOG.info("after the use case");

        JsonNode inside = logLine(output, "inside the use case");
        assertThat(inside.path("orderId").asString()).isEqualTo("order-1");
        assertThat(inside.path("paymentAttemptId").asString()).isEqualTo("attempt-1");
        assertThat(inside.path("checkoutKey").asString()).isEqualTo("a \"quoted\"\nkey");
        assertThat(inside.path("service").path("name").asString()).isEqualTo("order-processing-service");
        assertThat(logLine(output, "after the use case").has("orderId")).isFalse();
    }

    @Test
    void theMetricsShowTheConnectionPool() throws IOException, InterruptedException {
        assertThat(get("/actuator/prometheus"))
                .contains("hikaricp_connections_active{", "hikaricp_connections_pending{", "hikaricp_connections_max{");
    }

    @Test
    void noMeterOfTheServiceHasAnIdAsALabel() throws IOException, InterruptedException {
        get("/orders/0193e4a1-7c1e-7b52-9d0a-3f1c2b4d5e6f");

        assertThat(registry.find("http.server.requests").timer()).isNotNull();
        assertThat(MeterLabels.violationsIn(registry)).isEmpty();
    }

    private static JsonNode logLine(CapturedOutput output, String message) {
        return output.getOut()
                .lines()
                .filter(line -> line.contains(message))
                .map(JsonMapper.shared()::readTree)
                .findFirst()
                .orElseThrow();
    }

    private String get(String path) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .build();
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(request, HttpResponse.BodyHandlers.ofString()).body();
        }
    }
}
