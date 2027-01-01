package com.commerce.stripemock.webhook;

import static com.commerce.stripemock.support.RawStripeHttp.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.commerce.stripemock.StripeMockDatabase;
import com.commerce.stripemock.support.RawStripeHttp;
import com.commerce.stripemock.support.StripeMockTestApplication;
import com.commerce.stripemock.support.StripeRows;
import com.commerce.stripemock.support.StripeRows.DeliveryRow;
import com.commerce.stripemock.support.TestKeys;
import com.commerce.stripemock.support.WebhookReceiver.Delivery;
import com.stripe.exception.SignatureVerificationException;
import com.stripe.net.Webhook;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

/**
 * No event is lost (spec.md 8.5, T121-07 to T121-12). Each test has its own database, so the receiver gets only the one
 * event of the test, and the answers of the test go to that event.
 */
class RetryWebhookTest {

    private static final String INTENTS = "/v1/payment_intents";
    private static final Duration LIMIT = Duration.ofSeconds(15);
    /** Several runs of the sender, which looks every 50 ms. */
    private static final Duration SEVERAL_RUNS = Duration.ofMillis(300);
    /** Longer than each reply timeout of this class. */
    private static final Duration TOO_LATE = Duration.ofSeconds(30);

    private static final int UUID_V7 = 7;

    private final TestKeys keys;
    private final String label;
    private final String databaseUrl =
            "--STRIPE_MOCK_DB_URL=" + StripeMockDatabase.newDatabase().getUrl();

    /** {@link #start} sets both, because each test needs its own settings. */
    @SuppressWarnings("NullAway.Init")
    private StripeMockTestApplication stripeMock;

    @SuppressWarnings("NullAway.Init")
    private StripeRows rows;

    RetryWebhookTest(TestInfo test) {
        this.keys = new TestKeys(test);
        this.label = keys.next();
    }

    @AfterEach
    void stop() {
        if (stripeMock != null) {
            stripeMock.close();
        }
    }

    /** T121-07, the demo of the ticket. The wait is 1 s, because the signature holds its time in seconds. */
    @Test
    void anEventThatGotA500IsSentAgainWithANewSignature() throws SignatureVerificationException {
        start("--stripe-mock.webhook.retry-backoff=1s");
        stripeMock.receiver().answerNextWith(500, Duration.ZERO);

        String eventId = paidIntentEvent();
        awaitStatus(eventId, "delivered");

        List<Delivery> deliveries = stripeMock.receiver().deliveriesWith(label);
        assertThat(deliveries).hasSize(2);
        Delivery first = deliveries.getFirst();
        Delivery second = deliveries.getLast();
        assertThat(acceptedId(first)).isEqualTo(eventId);
        assertThat(acceptedId(second)).isEqualTo(eventId);
        assertThat(second.body()).isEqualTo(first.body());
        assertThat(signatureTime(second)).isGreaterThan(signatureTime(first));
        assertThat(rows.deliveries(eventId)).containsExactly(replied(1, 500), replied(2, 200));
    }

    /**
     * T121-08. The waits do not grow here, on purpose: a sender that takes the wrong entry of the list gives a gap outside
     * these limits.
     */
    @Test
    void anEventThatAlwaysFailsIsSentFourTimesAndThenFailed() {
        start("--stripe-mock.webhook.retry-backoff=1s,100ms,2s");
        stripeMock.receiver().answerWith(500);

        String eventId = paidIntentEvent();
        awaitStatus(eventId, "failed");

        assertThat(rows.nextAttemptAt(eventId)).isNull();
        assertThat(rows.deliveries(eventId))
                .containsExactly(replied(1, 500), replied(2, 500), replied(3, 500), replied(4, 500));
        List<Instant> times = rows.attemptTimes(eventId);
        assertThat(Duration.between(times.get(0), times.get(1)))
                .isBetween(Duration.ofSeconds(1), Duration.ofSeconds(2));
        assertThat(Duration.between(times.get(1), times.get(2)))
                .isBetween(Duration.ofMillis(100), Duration.ofSeconds(1));
        assertThat(Duration.between(times.get(2), times.get(3))).isGreaterThanOrEqualTo(Duration.ofSeconds(2));
        await().during(SEVERAL_RUNS)
                .atMost(LIMIT)
                .untilAsserted(() ->
                        assertThat(stripeMock.receiver().deliveriesWith(label)).hasSize(4));
    }

    /** T121-09, first part */
    @Test
    void aReplyThatComesTooLateIsATimeoutAndIsRetried() {
        start(
                "--stripe-mock.webhook.retry-backoff=100ms",
                "--stripe-mock.webhook.connect-timeout=2s",
                "--stripe-mock.webhook.reply-timeout=300ms");
        stripeMock.receiver().answerNextWith(200, TOO_LATE);

        String eventId = paidIntentEvent();
        awaitStatus(eventId, "delivered");

        assertThat(rows.deliveries(eventId)).containsExactly(noReply(1, "timeout"), replied(2, 200));
    }

    /** T121-09, second part. One wait in the list means two sends. */
    @Test
    void aClosedPortIsAConnectionErrorAndIsRetried() {
        start(
                "--stripe-mock.webhook.retry-backoff=100ms",
                "--stripe-mock.webhook.url=http://127.0.0.1:1/webhooks/stripe");

        String eventId = paidIntentEvent();
        awaitStatus(eventId, "failed");

        assertThat(rows.deliveries(eventId))
                .containsExactly(noReply(1, "connection_error"), noReply(2, "connection_error"));
    }

    /** T121-10. A sender that follows the redirect gets the {@code 200} in its first try. */
    @Test
    void aRedirectIsAFailedSendAndIsNotFollowed() {
        start("--stripe-mock.webhook.retry-backoff=100ms");
        stripeMock.receiver().answerNextWith(302, Duration.ZERO);

        String eventId = paidIntentEvent();
        awaitStatus(eventId, "delivered");

        assertThat(rows.deliveries(eventId)).containsExactly(replied(1, 302), replied(2, 200));
    }

    /** T121-11. The first application looks for events once at its start, and then not again for one hour. */
    @Test
    void anEventThatWasNotSentBeforeAStopIsSentAfterTheStart() throws SignatureVerificationException {
        start("--stripe-mock.webhook.poll-interval=1h");
        String eventId = paidIntentEvent();
        assertThat(rows.deliveryStatus(eventId)).isEqualTo("pending");
        stripeMock.close();
        assertThat(stripeMock.receiver().deliveriesWith(label)).isEmpty();

        start();
        awaitStatus(eventId, "delivered");

        List<Delivery> deliveries = stripeMock.receiver().deliveriesWith(label);
        assertThat(deliveries).hasSize(1);
        assertThat(acceptedId(deliveries.getFirst())).isEqualTo(eventId);
    }

    /**
     * T121-12, with a real stop during try 2 (flows.md, section 9, row 3). A stop is not an answer of the receiver, so it
     * leaves no row and uses no try. With one wait in the list, a row for it would make the event {@code failed}.
     */
    @Test
    void aSendThatAStopCutIsSentAgainWithTheSameTryNumber() {
        String[] settings = {
            "--stripe-mock.webhook.retry-backoff=100ms",
            "--stripe-mock.webhook.connect-timeout=500ms",
            "--stripe-mock.webhook.reply-timeout=4s",
            "--stripe-mock.webhook.lease=5s",
            // The stop waits this long for the request to send, and then it interrupts the send request connection.
            "--spring.lifecycle.timeout-per-shutdown-phase=100ms"
        };
        start(settings);
        // Try 1 fails and uses the only retry. Try 2 gets no answer before the stop.
        stripeMock.receiver().answerNextWith(500, Duration.ZERO);
        stripeMock.receiver().answerNextWith(200, TOO_LATE);
        String eventId = paidIntentEvent();
        await().atMost(LIMIT)
                .untilAsserted(() ->
                        assertThat(stripeMock.receiver().deliveriesWith(label)).hasSize(2));
        Instant leaseUntil = Objects.requireNonNull(rows.nextAttemptAt(eventId));
        // The receiver has the request of try 2 and still holds its answer, so this stop cuts the send.
        stripeMock.close();

        // The same database and a new receiver, which answers 200.
        start(settings);
        awaitStatus(eventId, "delivered");

        assertThat(rows.deliveries(eventId)).containsExactly(replied(1, 500), replied(2, 200));
        // The send after the restart waited for the end of the lease.
        assertThat(rows.attemptTimes(eventId).getLast()).isAfterOrEqualTo(leaseUntil);
        // The new receiver did not see the two requests from before the stop.
        assertThat(stripeMock.receiver().deliveriesWith(label)).hasSize(1);
    }

    /** PostgreSQL stores microseconds, so the lease must also be equal after the database has stored it. */
    @Test
    void aLeaseWithNanosecondsStillRecordsTheResult() {
        start("--stripe-mock.webhook.lease=PT15.000000001S");

        String eventId = paidIntentEvent();
        awaitStatus(eventId, "delivered");

        assertThat(rows.deliveries(eventId)).containsExactly(replied(1, 200));
    }

    /** On the database of this test. A second call is a restart, with a new receiver. */
    private void start(String... settings) {
        String[] arguments = new String[settings.length + 2];
        arguments[0] = databaseUrl;
        arguments[1] = "--stripe-mock.webhook.poll-interval=50ms";
        System.arraycopy(settings, 0, arguments, 2, settings.length);
        stripeMock = StripeMockTestApplication.start(arguments);
        rows = new StripeRows(stripeMock);
    }

    /** Pays a new intent and gives the ID of its only event. */
    private String paidIntentEvent() {
        RawStripeHttp http = new RawStripeHttp(stripeMock);
        String form = "amount=129900&currency=inr&automatic_payment_methods[allow_redirects]=never&metadata[order_id]="
                + label;
        String intentId = json(post(http, INTENTS, form).body()).path("id").asString("");
        post(http, INTENTS + "/" + intentId + "/confirm", "payment_method=pm_card_visa");
        return rows.events(label).getFirst().id();
    }

    private HttpResponse<String> post(RawStripeHttp http, String path, String form) {
        HttpResponse<String> reply = http.sendWithKey(keys.next(), "POST", path, form);
        assertThat(reply.statusCode()).as(reply.body()).isEqualTo(200);
        return reply;
    }

    private void awaitStatus(String eventId, String status) {
        await().atMost(LIMIT)
                .pollInterval(Duration.ofMillis(20))
                .untilAsserted(() -> assertThat(rows.deliveryStatus(eventId)).isEqualTo(status));
    }

    private static DeliveryRow replied(int tryNumber, int status) {
        return new DeliveryRow(tryNumber, status, null, UUID_V7);
    }

    private static DeliveryRow noReply(int tryNumber, String failure) {
        return new DeliveryRow(tryNumber, null, failure, UUID_V7);
    }

    /** The {@code t} of the header {@code t=<seconds>,v1=<hex>}. */
    private static long signatureTime(Delivery delivery) {
        String signature = delivery.signature();
        return Long.parseLong(signature.substring("t=".length(), signature.indexOf(',')));
    }

    /** Throws if the signature does not fit the body, the secret and the time of now. */
    private String acceptedId(Delivery delivery) throws SignatureVerificationException {
        return Webhook.constructEvent(
                        delivery.body(),
                        delivery.signature(),
                        stripeMock.property("stripe-mock.webhook.signing-secret"))
                .getId();
    }
}
