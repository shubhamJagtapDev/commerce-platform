package com.commerce.orderprocessing.platform.observability;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Proves that the label check fails on a wrong meter. {@link ObservabilityTest} runs it on the application. */
class MeterLabelsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    @ParameterizedTest
    @CsvSource({
        "order.reserve, orderId, 42",
        "some.library.meter, customer_id, 42",
        "some.library.meter, checkout.key, abc",
        "order.reserve, result, 0193e4a1-7c1e-7b52-9d0a-3f1c2b4d5e6f",
        "http.server.requests, uri, /orders/0193e4a1-7c1e-7b52-9d0a-3f1c2b4d5e6f",
        "order.reserve, result, ORD-2612-7K3F9Q",
        "payment.provider.call, result, pi_3PqXyz123456",
        "order.reserve, shopper, anna"
    })
    void aLabelWithAnIdOrAKeyIsReported(String meter, String label, String value) {
        registry.counter(meter, label, value);

        assertThat(MeterLabels.violationsIn(registry))
                .singleElement()
                .asString()
                .contains(meter, label);
    }

    @Test
    void theLabelsOfTheDesignAreAccepted() {
        registry.timer("payment.provider.call", "operation", "confirm", "result", "declined");
        registry.timer("http.server.requests", "uri", "/orders/{orderId}");

        assertThat(MeterLabels.violationsIn(registry)).isEmpty();
    }
}
