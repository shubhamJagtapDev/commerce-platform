package com.commerce.stripemock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import com.commerce.stripemock.support.StripeMockTestApplication;
import com.commerce.stripemock.support.WebhookReceiver;
import com.stripe.exception.StripeException;
import com.stripe.model.Event;
import com.stripe.net.Webhook;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * T136-10: the parts that a phase 1 test needs work together.
 */
class SmokeTest {

    private static final Duration LIMIT = Duration.ofSeconds(5);
    private static final HttpClient HTTP =
            HttpClient.newBuilder().connectTimeout(LIMIT).build();

    private static StripeMockTestApplication stripeMock;

    @BeforeAll
    static void start() {
        stripeMock = StripeMockTestApplication.start();
    }

    @AfterAll
    static void stop() {
        stripeMock.close();
    }

    @Test
    void theApplicationIsReadyWithItsDatabase() throws Exception {
        HttpResponse<String> reply = HTTP.send(
                HttpRequest.newBuilder(stripeMock.url("/actuator/health/readiness"))
                        .timeout(LIMIT)
                        .build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(reply.body()).contains("\"status\":\"UP\"");
    }

    @Test
    void theSdkReachesStripeMock() {
        assertThatExceptionOfType(StripeException.class)
                .isThrownBy(() -> stripeMock.client().v1().paymentIntents().retrieve("pi_missing"))
                .satisfies(error -> assertThat(error.getStatusCode()).isEqualTo(404));
    }

    @Test
    void theApplicationSendsItsWebhooksToTheReceiver() {
        assertThat(stripeMock.property("stripe-mock.webhook.url"))
                .isEqualTo(stripeMock.receiver().url().toString());
    }

    /** The test sends the event itself, to its own receiver: stripe-mock sends its events to the shared one. */
    @Test
    void theReceiverKeepsAnEventThatTheSdkAccepts() throws Exception {
        String body = "{\"id\":\"evt_smoke\",\"object\":\"event\",\"type\":\"payment_intent.succeeded\"}";
        String secret = stripeMock.property("stripe-mock.webhook.signing-secret");

        try (WebhookReceiver receiver = WebhookReceiver.start()) {
            int status = post(receiver.url(), body, signature(secret, body));
            WebhookReceiver.Delivery delivery = receiver.next(LIMIT);
            Event event = Webhook.constructEvent(delivery.body(), delivery.signature(), secret);

            assertThat(status).isEqualTo(200);
            assertThat(event.getId()).isEqualTo("evt_smoke");
            assertThat(event.getType()).isEqualTo("payment_intent.succeeded");
        }
    }

    /** A test of COM-121 makes the sender try again, or lets it time out. */
    @Test
    void theReceiverAnswersAsATestSetsIt() throws Exception {
        try (WebhookReceiver receiver = WebhookReceiver.start()) {
            receiver.answerWith(500);
            receiver.answerAfter(Duration.ofMillis(300));
            long sent = System.nanoTime();

            int status = post(receiver.url(), "{}", "");

            assertThat(status).isEqualTo(500);
            assertThat(Duration.ofNanos(System.nanoTime() - sent)).isGreaterThanOrEqualTo(Duration.ofMillis(300));
        }
    }

    @Test
    void aTestCanChangeAKeyThatTheStartSets() {
        String closedPort = "http://127.0.0.1:1/webhooks/stripe";

        try (StripeMockTestApplication other =
                StripeMockTestApplication.start("--stripe-mock.webhook.url=" + closedPort)) {
            assertThat(other.property("stripe-mock.webhook.url")).isEqualTo(closedPort);
        }
    }

    @Test
    void theJdkDoesNotSendAPostASecondTime() {
        assertThat(System.getProperty("sun.net.http.retryPost")).isEqualTo("false");
    }

    /** The {@code Stripe-Signature} header: the time of the send, and the HMAC of the time and the body. */
    private static String signature(String secret, String body) throws NoSuchAlgorithmException, InvalidKeyException {
        long time = Instant.now().getEpochSecond();
        return "t=" + time + ",v1=" + Webhook.Util.computeHmacSha256(secret, time + "." + body);
    }

    private static int post(URI url, String body, String signature) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(url)
                .timeout(LIMIT)
                .header("Stripe-Signature", signature)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return HTTP.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }
}
