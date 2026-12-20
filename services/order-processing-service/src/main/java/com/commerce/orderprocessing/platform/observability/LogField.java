package com.commerce.orderprocessing.platform.observability;

/** The fields that join the log lines of one case. An ID is a log field, and never a label of a metric. */
public enum LogField {
    ORDER_ID("orderId"),
    PAYMENT_ATTEMPT_ID("paymentAttemptId"),
    CHECKOUT_KEY("checkoutKey");

    private final String key;

    LogField(String key) {
        this.key = key;
    }

    String key() {
        return key;
    }
}
