package com.commerce.stripemock.webhook;

import static com.commerce.stripemock.support.RawStripeHttp.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.commerce.stripemock.support.RawStripeHttp;
import com.commerce.stripemock.support.StripeMockTestApplication;
import com.commerce.stripemock.support.StripeRows;
import com.commerce.stripemock.support.TestKeys;
import com.commerce.stripemock.support.UncommittedEvent;
import com.commerce.stripemock.support.WebhookReceiver.Delivery;
import com.stripe.exception.SignatureVerificationException;
import com.stripe.model.Event;
import com.stripe.net.Webhook;
import java.net.URLEncoder;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;

/**
 * A committed event arrives at the receiver, signed (spec.md 8.5, T121-01 to T121-05). The receiver also gets events
 * that other test classes left in the shared database, so each test looks only for its own label.
 */
class SendWebhookTest {

    private static final String INTENTS = "/v1/payment_intents";
    private static final Duration LIMIT = Duration.ofSeconds(15);
    /** Several runs of the sender, which looks every 50 ms. */
    private static final Duration SEVERAL_RUNS = Duration.ofMillis(300);

    private static StripeMockTestApplication stripeMock;
    private static RawStripeHttp http;
    private static StripeRows rows;

    private final TestKeys keys;
    /** The {@code order_id} of the intents of this test. Each event body contains it. */
    private final String label;

    SendWebhookTest(TestInfo test) {
        this.keys = new TestKeys(test);
        this.label = keys.next();
    }

    @BeforeAll
    static void start() {
        stripeMock = StripeMockTestApplication.start(
                "--stripe-mock.webhook.poll-interval=50ms",
                "--stripe-mock.refund.fail-delay=200ms",
                "--stripe-mock.refund.timer-interval=50ms");
        http = new RawStripeHttp(stripeMock);
        rows = new StripeRows(stripeMock);
    }

    @AfterAll
    static void stop() {
        stripeMock.close();
    }

    /** T121-01, the demo of the ticket. The SDK checks the signature as the order service will. */
    @Test
    void aPaidIntentSendsASignedEvent() throws SignatureVerificationException {
        String intentId = newIntent(label, "");
        confirm(intentId, "pm_card_visa", 200);

        Event event = accepted(awaitDeliveries(label, 1).getFirst());

        assertThat(event.getType()).isEqualTo("payment_intent.succeeded");
        assertThat(event.getId()).isEqualTo(rows.events(label).getFirst().id());
        assertThat(json(event.getData().getObject().toJson()).path("id").asString(""))
                .isEqualTo(intentId);
    }

    /** api.md, section 5.2 */
    @Test
    void theRequestHasTheHeadersOfStripe() {
        paidIntent(label);

        Delivery delivery = awaitDeliveries(label, 1).getFirst();

        assertThat(MediaType.parseMediaType(delivery.contentType()))
                .isEqualTo(new MediaType(MediaType.APPLICATION_JSON, StandardCharsets.UTF_8));
        assertThat(delivery.userAgent()).isEqualTo("Stripe/1.0 (+https://stripe.com/docs/webhooks)");
        // Ten digits: seconds. The SDK also accepts milliseconds, because it refuses only an old time.
        assertThat(delivery.signature()).matches("t=[0-9]{10},v1=[0-9a-f]{64}");
    }

    /** T121-02: a decline, a payment, a cancel and a refund that fails later cause all six types. */
    @Test
    void eachEventTypeArrivesWithTheKeysOfStripe() throws SignatureVerificationException {
        String paid = newIntent(label, "");
        confirm(paid, "pm_card_chargeDeclined", 402);
        confirm(paid, "pm_card_refundFail", 200);
        // A refund has its own metadata, so its events need the label too.
        post("/v1/refunds", "payment_intent=" + paid + "&metadata[order_id]=" + label, 200);
        post(INTENTS + "/" + newIntent(label, "") + "/cancel", "", 200);

        List<Delivery> deliveries = awaitDeliveries(label, 6);

        assertThat(deliveries)
                .extracting(delivery -> json(delivery.body()).path("type").asString(""))
                .containsExactlyInAnyOrder(
                        "payment_intent.payment_failed",
                        "payment_intent.succeeded",
                        "payment_intent.canceled",
                        "refund.created",
                        "refund.updated",
                        "refund.failed");
        for (Delivery delivery : deliveries) {
            assertThat(json(delivery.body()).propertyNames())
                    .containsExactly(
                            "id",
                            "object",
                            "api_version",
                            "created",
                            "data",
                            "livemode",
                            "pending_webhooks",
                            "request",
                            "type");
            assertThat(accepted(delivery).getApiVersion()).isEqualTo("2025-12-15.clover");
        }
        // The stored text, and not a second conversion of it.
        assertThat(deliveries)
                .extracting(Delivery::body)
                .containsExactlyInAnyOrderElementsOf(rows.events(label).stream()
                        .map(StripeRows.EventRow::body)
                        .toList());
    }

    /** T121-03: the signature covers the UTF-8 bytes, and the same bytes are sent. */
    @Test
    void aRupeeSignArrivesWithAGoodSignature() throws SignatureVerificationException {
        String note = "Paid ₹1,299";
        String intentId = newIntent(label, "&metadata[note]=" + URLEncoder.encode(note, StandardCharsets.UTF_8));
        confirm(intentId, "pm_card_visa", 200);

        Delivery delivery = awaitDeliveries(label, 1).getFirst();

        assertThat(accepted(delivery).getType()).isEqualTo("payment_intent.succeeded");
        JsonNode metadata = json(delivery.body()).path("data").path("object").path("metadata");
        assertThat(metadata.path("note").asString("")).isEqualTo(note);
    }

    /** T121-04 */
    @Test
    void a2xxFinishesTheEventWithOneDeliveryRow() {
        paidIntent(label);
        String eventId = rows.events(label).getFirst().id();

        await().atMost(LIMIT)
                .untilAsserted(() -> assertThat(rows.deliveryStatus(eventId)).isEqualTo("delivered"));

        assertThat(rows.deliveries(eventId)).containsExactly(new StripeRows.DeliveryRow(1, 200, null, 7));
        await().during(SEVERAL_RUNS)
                .atMost(LIMIT)
                .untilAsserted(() ->
                        assertThat(stripeMock.receiver().deliveriesWith(label)).hasSize(1));
    }

    /**
     * schema.md, section 6.5: no transaction is open during the HTTP call. The receiver still holds its answer when the
     * test reads the row. The test sees only committed rows, so it finds the lease only if the claim has committed.
     */
    @Test
    void theClaimCommitsBeforeTheSend() {
        stripeMock.receiver().answerAfter(Duration.ofSeconds(1));
        try {
            paidIntent(label);
            awaitDeliveries(label, 1);

            String eventId = rows.events(label).getFirst().id();
            assertThat(rows.nextAttemptAt(eventId)).isAfter(Instant.now().plusSeconds(5));
        } finally {
            stripeMock.receiver().answerAfter(Duration.ZERO);
        }
    }

    /**
     * T121-05. A payment that arrives proves that the sender ran after the insert. Three of them are three runs or more,
     * so the test needs no sleep.
     */
    @Test
    void anEventIsSentOnlyAfterItsCommit() throws Exception {
        try (UncommittedEvent event = UncommittedEvent.insert(stripeMock, label)) {
            for (int run = 1; run <= 3; run++) {
                String otherLabel = keys.next();
                paidIntent(otherLabel);
                awaitDeliveries(otherLabel, 1);
            }
            assertThat(stripeMock.receiver().deliveriesWith(label)).isEmpty();

            event.commit();

            Delivery delivery = awaitDeliveries(label, 1).getFirst();
            assertThat(accepted(delivery).getId()).isEqualTo(event.id());
        }
    }

    private void paidIntent(String orderId) {
        confirm(newIntent(orderId, ""), "pm_card_visa", 200);
    }

    /** {@code more} is empty, or starts with {@code &}. */
    private String newIntent(String orderId, String more) {
        String form = "amount=129900&currency=inr&automatic_payment_methods[allow_redirects]=never&metadata[order_id]="
                + orderId + more;
        return json(post(INTENTS, form, 200).body()).path("id").asString("");
    }

    private void confirm(String intentId, String paymentMethod, int expectedStatus) {
        post(INTENTS + "/" + intentId + "/confirm", "payment_method=" + paymentMethod, expectedStatus);
    }

    private HttpResponse<String> post(String path, String form, int expectedStatus) {
        HttpResponse<String> reply = http.sendWithKey(keys.next(), "POST", path, form);
        assertThat(reply.statusCode()).as(reply.body()).isEqualTo(expectedStatus);
        return reply;
    }

    private static List<Delivery> awaitDeliveries(String label, int count) {
        return await().atMost(LIMIT)
                .pollInterval(Duration.ofMillis(20))
                .until(() -> stripeMock.receiver().deliveriesWith(label), found -> found.size() >= count);
    }

    /** Throws if the signature does not fit the body, the secret and the time of now. */
    private static Event accepted(Delivery delivery) throws SignatureVerificationException {
        return Webhook.constructEvent(
                delivery.body(), delivery.signature(), stripeMock.property("stripe-mock.webhook.signing-secret"));
    }
}
