package com.commerce.stripemock.refund;

import static com.commerce.stripemock.support.RawStripeHttp.json;
import static org.assertj.core.api.Assertions.assertThat;

import com.commerce.stripemock.support.RawStripeHttp;
import com.commerce.stripemock.support.TestKeys;
import java.net.http.HttpResponse;
import tools.jackson.databind.JsonNode;

/** The calls that a refund test needs: make a payment, refund it, and read the refunds. */
final class RefundRequests {

    static final String REFUNDS = "/v1/refunds";
    private static final String INTENTS = "/v1/payment_intents";

    private final RawStripeHttp http;
    private final TestKeys keys;

    RefundRequests(RawStripeHttp http, TestKeys keys) {
        this.http = http;
        this.keys = keys;
    }

    /** An open intent. PostgreSQL makes its {@code order_id} the label. */
    String newIntent(String label, long amount) {
        return json(ok(http.send(
                                "POST",
                                INTENTS,
                                "amount=" + amount
                                        + "&currency=inr&automatic_payment_methods[allow_redirects]=never&metadata[order_id]="
                                        + label))
                        .body())
                .path("id")
                .asString("");
    }

    String paidIntent(String label, long amount) {
        String intentId = newIntent(label, amount);
        ok(confirm(intentId, "pm_card_visa"));
        return intentId;
    }

    HttpResponse<String> confirm(String intentId, String paymentMethod) {
        return http.sendWithKey(
                keys.next(), "POST", INTENTS + "/" + intentId + "/confirm", "payment_method=" + paymentMethod);
    }

    HttpResponse<String> cancel(String intentId) {
        return http.sendWithKey(keys.next(), "POST", INTENTS + "/" + intentId + "/cancel", "");
    }

    /** {@code more} is empty, or starts with {@code &}. */
    HttpResponse<String> refund(String key, String intentId, String more) {
        return http.sendWithKey(key, "POST", REFUNDS, "payment_intent=" + intentId + more);
    }

    /** A refund that must work, with a new key. */
    JsonNode refunded(String intentId, String more) {
        return json(ok(refund(keys.next(), intentId, more)).body());
    }

    HttpResponse<String> read(String refundId) {
        return http.send("GET", REFUNDS + "/" + refundId, null);
    }

    /** {@code more} is empty, or starts with {@code &}. */
    HttpResponse<String> list(String intentId, String more) {
        return http.send("GET", REFUNDS + "?payment_intent=" + intentId + more, null);
    }

    static HttpResponse<String> ok(HttpResponse<String> reply) {
        assertThat(reply.statusCode()).as(reply.body()).isEqualTo(200);
        return reply;
    }
}
