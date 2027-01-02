package com.commerce.stripemock.stripeapi;

/** What a /v1 call does. A fault rule and the journal use these names (api.md, section 6). */
public enum Operation {
    PAYMENT_INTENT_CREATE("payment_intent.create"),
    PAYMENT_INTENT_CONFIRM("payment_intent.confirm"),
    PAYMENT_INTENT_RETRIEVE("payment_intent.retrieve"),
    PAYMENT_INTENT_CANCEL("payment_intent.cancel"),
    REFUND_CREATE("refund.create"),
    REFUND_RETRIEVE("refund.retrieve"),
    REFUND_LIST("refund.list");

    public final String value;

    Operation(String value) {
        this.value = value;
    }
}
