package com.commerce.stripemock.refund;

import static com.commerce.stripemock.refund.RefundRequests.PENDING_REFUND;
import static com.commerce.stripemock.refund.RefundRequests.REFUND_FAIL;
import static com.commerce.stripemock.refund.RefundRequests.ok;
import static com.commerce.stripemock.support.RawStripeHttp.assertError;
import static com.commerce.stripemock.support.RawStripeHttp.header;
import static com.commerce.stripemock.support.RawStripeHttp.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.commerce.stripemock.support.RawStripeHttp;
import com.commerce.stripemock.support.StripeMockTestApplication;
import com.commerce.stripemock.support.StripeRows;
import com.commerce.stripemock.support.TestKeys;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import tools.jackson.databind.JsonNode;

/** A refund changes by itself after its {@code 200} (spec.md 8.4, T116-45 to T116-47). */
class RefundStatusChangeJobTest {

    private static final Duration LIMIT = Duration.ofSeconds(15);

    private static StripeMockTestApplication stripeMock;

    private final TestKeys keys;
    private final RefundRequests requests;
    private final StripeRows rows;
    /** The {@code order_id} of the intents of this test. PostgreSQL makes it the label. */
    private final String label;

    RefundStatusChangeJobTest(TestInfo test) {
        this.keys = new TestKeys(test);
        this.requests = new RefundRequests(new RawStripeHttp(stripeMock), keys);
        this.rows = new StripeRows(stripeMock);
        this.label = keys.next();
    }

    @BeforeAll
    static void start() {
        stripeMock = StripeMockTestApplication.start(
                "--stripe-mock.refund.fail-delay=200ms",
                "--stripe-mock.refund.pending-settle-delay=200ms",
                "--stripe-mock.refund.timer-interval=50ms");
    }

    @AfterAll
    static void stop() {
        stripeMock.close();
    }

    /** T116-45, the demo of the ticket. */
    @Test
    void aRefundOfTheRefundFailCardFailsLater() {
        String intentId = requests.paidIntent(label, 1000, REFUND_FAIL);

        JsonNode created = requests.refunded(intentId, "");
        JsonNode failed = requests.awaitStatus(created, "failed");

        assertThat(created.path("status").asString("")).isEqualTo("succeeded");
        assertThat(created.path("failure_reason").isNull()).isTrue();
        assertThat(created.path("failure_balance_transaction").isNull()).isTrue();
        assertThat(failed.path("failure_reason").asString("")).isEqualTo("expired_or_canceled_card");
        assertThat(failed.path("failure_balance_transaction").asString("")).matches("txn_[0-9A-Za-z]{24}");
        assertThat(failed.path("pending_reason").isNull()).isTrue();
        assertJobEvents(failed, "refund.updated", "refund.failed");
    }

    /** T116-46: the replay shows the old reply, and the read shows the row of now. */
    @Test
    void afterTheFailureAReplayStillSucceedsAndANewKeyIsRefused() {
        String intentId = requests.paidIntent(label, 1000, REFUND_FAIL);
        String key = keys.next();
        HttpResponse<String> first = ok(requests.refund(key, intentId, "&amount=600"));
        JsonNode created = json(first.body());
        requests.awaitStatus(created, "failed");

        HttpResponse<String> replayed = ok(requests.refund(key, intentId, "&amount=600"));
        HttpResponse<String> refused = requests.refund(keys.next(), intentId, "&amount=100");

        assertThat(replayed.body()).isEqualTo(first.body()).contains("\"status\":\"succeeded\"");
        assertThat(header(replayed, "Idempotent-Replayed")).isEqualTo("true");
        JsonNode error = assertError(refused, 400, null, null);
        assertThat(error.path("message").asString(""))
                .isEqualTo("A previous attempt to refund charge "
                        + created.path("charge").asString("") + " failed.");
        assertThat(rows.refunds(intentId)).hasSize(1);
    }

    /** T116-47 */
    @Test
    void aRefundOfThePendingRefundCardSucceedsLater() {
        String intentId = requests.paidIntent(label, 1000, PENDING_REFUND);

        JsonNode created = requests.refunded(intentId, "");
        JsonNode settled = requests.awaitStatus(created, "succeeded");

        assertThat(created.path("status").asString("")).isEqualTo("pending");
        assertThat(created.path("pending_reason").asString("")).isEqualTo("insufficient_funds");
        assertThat(settled.path("pending_reason").isNull()).isTrue();
        assertThat(settled.path("failure_reason").isNull()).isTrue();
        assertJobEvents(settled, "refund.updated");
    }

    /** Only the two refund cards change later. The second refund proves that the job ran after the first one. */
    @Test
    void aRefundOfAnotherCardNeverChanges() {
        JsonNode visa = requests.refunded(requests.paidIntent(label, 1000), "");
        JsonNode later = requests.refunded(requests.paidIntent(keys.next(), 1000, REFUND_FAIL), "");
        requests.awaitStatus(later, "failed");

        assertThat(json(ok(requests.read(visa.path("id").asString(""))).body())).isEqualTo(visa);
        assertThat(rows.events(label))
                .extracting(StripeRows.EventRow::type)
                .containsExactly("payment_intent.succeeded", "refund.created");
    }

    /**
     * The events of the job, after the two of the calls. Several job runs pass first, so a second change would show.
     * No call caused these events: both keys of {@code request} exist and are {@code null} (api.md, section 5.1).
     */
    private void assertJobEvents(JsonNode refundNow, String... types) {
        await().during(Duration.ofMillis(300))
                .atMost(LIMIT)
                .untilAsserted(() -> assertThat(jobEvents())
                        .extracting(StripeRows.EventRow::type)
                        .containsExactlyInAnyOrder(types));
        assertThat(jobEvents()).allSatisfy(row -> {
            JsonNode event = json(row.body());
            assertThat(event.path("type").asString("")).isEqualTo(row.type());
            assertThat(event.path("data").path("object")).isEqualTo(refundNow);
            assertThat(event.path("request")).isEqualTo(json("{\"id\":null,\"idempotency_key\":null}"));
        });
    }

    private List<StripeRows.EventRow> jobEvents() {
        return rows.events(label).stream()
                .filter(event ->
                        !List.of("payment_intent.succeeded", "refund.created").contains(event.type()))
                .toList();
    }
}
