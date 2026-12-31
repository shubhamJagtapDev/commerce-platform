package com.commerce.stripemock.refund;

import static com.commerce.stripemock.refund.RefundRequests.PENDING_REFUND;
import static com.commerce.stripemock.refund.RefundRequests.REFUND_FAIL;
import static com.commerce.stripemock.support.RawStripeHttp.assertError;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.commerce.stripemock.support.RawStripeHttp;
import com.commerce.stripemock.support.RowLock;
import com.commerce.stripemock.support.StripeMockTestApplication;
import com.commerce.stripemock.support.StripeRows;
import com.commerce.stripemock.support.TestKeys;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import tools.jackson.databind.JsonNode;

/**
 * The job with other settings (spec.md 8.4, T116-48 and T116-49). Each test starts the application itself: all
 * tests share one database, so the fast job of {@link RefundStatusChangeJobTest} would change these refunds too.
 */
class RefundStatusChangeJobSettingsTest {

    private static final Duration LIMIT = Duration.ofSeconds(15);
    private static final String FAST_JOB = "--stripe-mock.refund.timer-interval=50ms";
    /** The job runs once at the start, before the test makes a refund, and then not again. */
    private static final String NO_JOB = "--stripe-mock.refund.timer-interval=1h";

    private final TestKeys keys;
    private final String label;

    RefundStatusChangeJobSettingsTest(TestInfo test) {
        this.keys = new TestKeys(test);
        this.label = keys.next();
    }

    /** T116-48. The refund stays pending for the whole test, so it is a pending one that counts. */
    @Test
    void aPendingRefundCountsInTheTotal() {
        try (StripeMockTestApplication stripeMock =
                StripeMockTestApplication.start("--stripe-mock.refund.pending-settle-delay=1h")) {
            RefundRequests requests = requestsTo(stripeMock);
            String intentId = requests.paidIntent(label, 1000, PENDING_REFUND);
            requests.refunded(intentId, "&amount=600");

            HttpResponse<String> tooLarge = requests.refund(keys.next(), intentId, "&amount=401");
            JsonNode rest = requests.refunded(intentId, "");

            assertError(tooLarge, 400, null, "amount");
            assertThat(rest.path("amount").asLong()).isEqualTo(400);
            assertThat(new StripeRows(stripeMock).refunds(intentId))
                    .extracting(StripeRows.RefundRow::status)
                    .containsExactly("pending", "pending");
        }
    }

    /** Each card has its own delay, and the job leaves a refund alone that is not due yet. */
    @Test
    void aRefundThatIsNotDueDoesNotChange() {
        try (StripeMockTestApplication stripeMock = StripeMockTestApplication.start(
                "--stripe-mock.refund.fail-delay=200ms", "--stripe-mock.refund.pending-settle-delay=1h", FAST_JOB)) {
            RefundRequests requests = requestsTo(stripeMock);
            JsonNode notDue = requests.refunded(requests.paidIntent(label, 1000, PENDING_REFUND), "");
            JsonNode due = requests.refunded(requests.paidIntent(label, 1000, REFUND_FAIL), "");

            requests.awaitStatus(due, "failed");

            assertThat(statusOf(requests, notDue)).isEqualTo("pending");
        }
    }

    /**
     * T116-49. The second start has a delay of 1 h: the time of the row decides, and not the setting. Several runs of the
     * job pass before the last check, so a second change would show.
     */
    @Test
    void aRefundThatBecomesDueDuringAStopChangesAfterTheStart() {
        JsonNode refund;
        try (StripeMockTestApplication beforeTheStop =
                StripeMockTestApplication.start("--stripe-mock.refund.fail-delay=500ms", NO_JOB)) {
            RefundRequests requests = requestsTo(beforeTheStop);
            refund = requests.refunded(requests.paidIntent(label, 1000, REFUND_FAIL), "");
        }

        try (StripeMockTestApplication afterTheStart =
                StripeMockTestApplication.start("--stripe-mock.refund.fail-delay=1h", FAST_JOB)) {
            requestsTo(afterTheStart).awaitStatus(refund, "failed");
            StripeRows rows = new StripeRows(afterTheStart);
            await().during(Duration.ofMillis(300))
                    .atMost(LIMIT)
                    .untilAsserted(() -> assertThat(rows.events(label))
                            .extracting(StripeRows.EventRow::type)
                            .containsExactlyInAnyOrder(
                                    "payment_intent.succeeded", "refund.created", "refund.updated", "refund.failed"));
        }
    }

    /**
     * schema.md 6.4: {@code SKIP LOCKED}. The test holds the lock until the other refund has changed. A job that waits for
     * the locked row would fail at its {@code lock_timeout} on each run, and change neither of them.
     */
    @Test
    void aLockedRefundDoesNotStopTheOthers() throws Exception {
        try (StripeMockTestApplication noJob =
                StripeMockTestApplication.start("--stripe-mock.refund.fail-delay=1ms", NO_JOB)) {
            RefundRequests requests = requestsTo(noJob);
            JsonNode locked = requests.refunded(requests.paidIntent(label, 1000, REFUND_FAIL), "");
            JsonNode free = requests.refunded(requests.paidIntent(label, 1000, REFUND_FAIL), "");

            try (RowLock lock = RowLock.ofRefund(noJob, locked.path("id").asString(""));
                    StripeMockTestApplication withJob = StripeMockTestApplication.start(FAST_JOB)) {
                await().atMost(LIMIT)
                        .untilAsserted(
                                () -> assertThat(statusOf(requests, free)).isEqualTo("failed"));
                assertThat(statusOf(requests, locked)).isEqualTo("succeeded");

                lock.close();
                requestsTo(withJob).awaitStatus(locked, "failed");
            }
        }
    }

    private RefundRequests requestsTo(StripeMockTestApplication stripeMock) {
        return new RefundRequests(new RawStripeHttp(stripeMock), keys);
    }

    private static String statusOf(RefundRequests requests, JsonNode refund) {
        return RawStripeHttp.json(
                        RefundRequests.ok(requests.read(refund.path("id").asString("")))
                                .body())
                .path("status")
                .asString("");
    }
}
