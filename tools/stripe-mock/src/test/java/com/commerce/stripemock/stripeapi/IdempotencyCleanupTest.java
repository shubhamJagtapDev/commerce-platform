package com.commerce.stripemock.stripeapi;

import static com.commerce.stripemock.support.RawStripeHttp.header;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.commerce.stripemock.support.IdempotencyRows;
import com.commerce.stripemock.support.RawStripeHttp;
import com.commerce.stripemock.support.StripeMockTestApplication;
import com.commerce.stripemock.support.TestKeys;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

/** The two cleanups of {@code idempotency_record}. Each test starts the application with its own settings. */
class IdempotencyCleanupTest {

    private static final String PATH = "/v1/payment_intents";
    private static final Duration LIMIT = Duration.ofSeconds(15);

    private final TestKeys keys;

    IdempotencyCleanupTest(TestInfo test) {
        this.keys = new TestKeys(test);
    }

    /** T116-19 */
    @Test
    void aStartDeletesAClaimAndKeepsASavedReply() {
        String savedKey = keys.next();
        String claimedKey = keys.next();
        HttpResponse<String> saved;
        try (StripeMockTestApplication beforeTheStop = StripeMockTestApplication.start()) {
            saved = create(beforeTheStop, savedKey);
            new IdempotencyRows(beforeTheStop)
                    .insertClaim(claimedKey, "POST\n/v1/payment_intents\namount=1000\ncurrency=inr\n");
            assertThat(create(beforeTheStop, claimedKey).statusCode()).isEqualTo(409);
        }

        try (StripeMockTestApplication afterTheStart = StripeMockTestApplication.start()) {
            HttpResponse<String> claimed = create(afterTheStart, claimedKey);
            HttpResponse<String> replay = create(afterTheStart, savedKey);

            assertThat(claimed.statusCode()).as(claimed.body()).isEqualTo(200);
            assertThat(header(claimed, "Idempotent-Replayed")).isEmpty();
            assertThat(replay.body()).isEqualTo(saved.body());
            assertThat(header(replay, "Idempotent-Replayed")).isEqualTo("true");
            assertThat(header(replay, "Original-Request")).isEqualTo(header(saved, "Request-Id"));
        }
    }

    /** T116-20 */
    @Test
    void afterTheRetentionTimeTheSameKeyMakesANewIntent() {
        String key = keys.next();
        try (StripeMockTestApplication stripeMock = StripeMockTestApplication.start(
                "--stripe-mock.idempotency.retention=3s", "--stripe-mock.idempotency.cleanup-interval=200ms")) {
            HttpResponse<String> first = create(stripeMock, key);
            assertThat(create(stripeMock, key).body()).isEqualTo(first.body());

            await().atMost(LIMIT).untilAsserted(() -> {
                HttpResponse<String> later = create(stripeMock, key);
                assertThat(later.statusCode()).as(later.body()).isEqualTo(200);
                assertThat(header(later, "Idempotent-Replayed")).isEmpty();
                assertThat(later.body()).isNotEqualTo(first.body());
            });
        }
    }

    /**
     * lld.md 10.3: one run deletes batches of 500 until a batch is not full. The interval stays at 1 h, so only the
     * run at the start can delete these rows.
     */
    @Test
    void oneRunDeletesEveryOldReplyAndKeepsTheYoungOnes() {
        String old = keys.next();
        String young = keys.next();
        try (StripeMockTestApplication beforeTheStop = StripeMockTestApplication.start()) {
            IdempotencyRows rows = new IdempotencyRows(beforeTheStop);
            rows.insertSavedReplies(old, 1001, "25 hours");
            rows.insertSavedReplies(young, 1, "23 hours");
        }

        try (StripeMockTestApplication afterTheStart = StripeMockTestApplication.start()) {
            IdempotencyRows rows = new IdempotencyRows(afterTheStart);

            await().atMost(LIMIT)
                    .untilAsserted(() -> assertThat(rows.count(old)).isZero());
            assertThat(rows.count(young)).isEqualTo(1);
        }
    }

    private static HttpResponse<String> create(StripeMockTestApplication stripeMock, String key) {
        return new RawStripeHttp(stripeMock).sendWithKey(key, "POST", PATH, "amount=1000&currency=inr");
    }
}
