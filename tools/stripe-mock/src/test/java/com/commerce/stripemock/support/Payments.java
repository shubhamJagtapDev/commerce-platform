package com.commerce.stripemock.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import org.jspecify.annotations.Nullable;

/** Makes and confirms the payment intents that a fault test needs. */
public final class Payments {

    private static final String INTENTS = "/v1/payment_intents";

    private final RawStripeHttp http;

    public Payments(RawStripeHttp http) {
        this.http = http;
    }

    /** Gives the ID of a new intent with this label. */
    public String newIntent(String label) {
        return createdId(http.send("POST", INTENTS, createForm(label)));
    }

    public static String createForm(String label) {
        return "amount=1000&currency=inr&automatic_payment_methods[allow_redirects]=never&metadata[order_id]=" + label;
    }

    /** The ID in the reply of a create that worked. */
    public static String createdId(HttpResponse<String> reply) {
        assertThat(reply.statusCode()).as(reply.body()).isEqualTo(200);
        return RawStripeHttp.json(reply.body()).path("id").asString("");
    }

    /** With a card that pays. */
    public HttpResponse<String> confirm(@Nullable String key, String intentId) {
        return confirm(key, intentId, "pm_card_visa");
    }

    /** Without an {@code Idempotency-Key} header when {@code key} is {@code null}. */
    public HttpResponse<String> confirm(@Nullable String key, String intentId, String paymentMethod) {
        String path = INTENTS + "/" + intentId + "/confirm";
        String form = "payment_method=" + paymentMethod;
        return key == null ? http.send("POST", path, form) : http.sendWithKey(key, "POST", path, form);
    }
}
