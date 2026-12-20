package com.commerce.orderprocessing.platform.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

class LogContextTest {

    @AfterEach
    void clear() {
        MDC.clear();
    }

    @Test
    void aFieldIsSetInsideTheBlockAndGoneAfterIt() {
        try (var ignored = LogContext.with(LogField.ORDER_ID, "order-1")) {
            assertThat(MDC.get("orderId")).isEqualTo("order-1");
        }

        assertThat(MDC.get("orderId")).isNull();
    }

    @Test
    void anInnerBlockGivesTheOuterValueBack() {
        try (var outer = LogContext.with(LogField.ORDER_ID, "order-1")) {
            try (var inner = LogContext.with(LogField.ORDER_ID, "order-2")) {
                assertThat(MDC.get("orderId")).isEqualTo("order-2");
            }
            assertThat(MDC.get("orderId")).isEqualTo("order-1");
        }
    }

    @Test
    void aFieldIsGoneAfterAFailure() {
        assertThatThrownBy(() -> {
                    try (var ignored = LogContext.with(LogField.CHECKOUT_KEY, "key-1")) {
                        throw new IllegalStateException();
                    }
                })
                .isInstanceOf(IllegalStateException.class);

        assertThat(MDC.get("checkoutKey")).isNull();
    }
}
