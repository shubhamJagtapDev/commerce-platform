package com.commerce.stripemock.webhook;

import static com.commerce.stripemock.support.RawStripeHttp.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.commerce.stripemock.platform.DatabaseTime;
import com.commerce.stripemock.support.RawStripeHttp;
import com.commerce.stripemock.support.StripeMockTestApplication;
import com.commerce.stripemock.support.StripeRows;
import com.commerce.stripemock.support.TestKeys;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * What a {@link DeliveryHook} can do to a webhook send. A stub takes the place of the real hook (lld.md, section 14). The
 * shared database holds events of other test classes, so each stub acts only on the label of its test.
 */
class DeliveryHookTest {

    private static final String INTENTS = "/v1/payment_intents";
    private static final Duration LIMIT = Duration.ofSeconds(15);
    private static final Duration SEVERAL_RUNS = Duration.ofMillis(300);
    private static final String FAST = "--stripe-mock.webhook.poll-interval=50ms";
    /** The sender looks for events once, at the start. */
    private static final String ONE_RUN = "--stripe-mock.webhook.poll-interval=1h";

    private final TestKeys keys;
    /** {@link #start} sets both, because each test needs its own hook. */
    @SuppressWarnings("NullAway.Init")
    private StripeMockTestApplication stripeMock;

    @SuppressWarnings("NullAway.Init")
    private StripeRows rows;

    DeliveryHookTest(TestInfo test) {
        this.keys = new TestKeys(test);
    }

    @AfterEach
    void stop() {
        if (stripeMock != null) {
            stripeMock.close();
        }
    }

    /** T121-13 */
    @Test
    void anEventThatTheHookMovesIsSentOnceAndNotBeforeItsNewTime() {
        String label = keys.next();
        CompletableFuture<Instant> movedTo = new CompletableFuture<>();
        start(
                new StubHook() {
                    @Override
                    public boolean shouldSend(Event event) {
                        assertInTransaction();
                        if (!label.equals(event.getScenarioLabel()) || movedTo.isDone()) {
                            return true;
                        }
                        Instant later = DatabaseTime.of(Instant.now().plusSeconds(1));
                        event.dueAt(later);
                        movedTo.complete(later);
                        return false;
                    }
                },
                FAST);

        String eventId = paidIntentEvent(label);
        Instant newTime = movedTo.orTimeout(LIMIT.toSeconds(), TimeUnit.SECONDS).join();
        awaitDelivered(eventId);
        assertThat(rows.attemptTimes(eventId))
                .singleElement()
                // Much later would be the lease of 15 s: the sender must leave the event as the hook set it.
                .satisfies(attemptedAt -> assertThat(attemptedAt).isBetween(newTime, newTime.plusSeconds(8)));
        await().during(SEVERAL_RUNS)
                .atMost(LIMIT)
                .untilAsserted(() ->
                        assertThat(stripeMock.receiver().deliveriesWith(label)).hasSize(1));
    }

    /** lld.md 10.1: "skipped" is not "nothing is due". The run goes on with the next event. */
    @Test
    void aSkippedEventDoesNotEndTheRun() {
        String skipped = keys.next();
        String next = keys.next();
        start(new StubHook(), ONE_RUN);
        String skippedEventId = paidIntentEvent(skipped);
        String nextEventId = paidIntentEvent(next);
        stripeMock.close();
        assertThat(stripeMock.receiver().deliveriesWith(skipped)).isEmpty();
        assertThat(stripeMock.receiver().deliveriesWith(next)).isEmpty();

        Instant later = DatabaseTime.of(Instant.now().plusSeconds(3600));
        start(
                new StubHook() {
                    @Override
                    public boolean shouldSend(Event event) {
                        if (skipped.equals(event.getScenarioLabel())) {
                            event.dueAt(later);
                            return false;
                        }
                        return true;
                    }
                },
                ONE_RUN);

        awaitDelivered(nextEventId);
        assertThat(rows.nextAttemptAt(skippedEventId)).isEqualTo(later);
        assertThat(stripeMock.receiver().deliveriesWith(skipped)).isEmpty();

        // The event must not stay due for the tests that share the database.
        stripeMock
                .jdbc()
                .sql("update stripe_mock.event set delivery_status = 'delivered', next_attempt_at = null where id = ?")
                .param(skippedEventId)
                .update();
    }

    /** lld.md 7.2: the change of the hook replaces the one of the sender. A copy of phase 2 works like this. */
    @Test
    void theHookCanMakeADeliveredEventDueAgain() {
        String label = keys.next();
        CompletableFuture<WebhookSendResult> firstResult = new CompletableFuture<>();
        start(
                new StubHook() {
                    @Override
                    public void afterSend(Event event, WebhookSendResult result) {
                        assertInTransaction();
                        if (!label.equals(event.getScenarioLabel())) {
                            return;
                        }
                        // The sender has already changed the event.
                        assertThat(event.getDeliveryStatus()).isEqualTo(DeliveryStatus.DELIVERED);
                        if (firstResult.complete(result)) {
                            event.dueAt(DatabaseTime.of(Instant.now()));
                        }
                    }
                },
                FAST);

        String eventId = paidIntentEvent(label);

        await().atMost(LIMIT)
                .untilAsserted(() -> assertThat(rows.deliveries(eventId))
                        .containsExactly(
                                new StripeRows.DeliveryRow(1, 200, null, 7),
                                new StripeRows.DeliveryRow(2, 200, null, 7)));
        awaitDelivered(eventId);
        assertThat(firstResult.join().delivered()).isTrue();
        assertThat(firstResult.join().status()).isEqualTo(200);
        assertThat(stripeMock.receiver().deliveriesWith(label)).hasSize(2);
    }

    private void start(DeliveryHook hook, String... settings) {
        stripeMock = StripeMockTestApplication.startWith(DeliveryHook.class, hook, settings);
        rows = new StripeRows(stripeMock);
    }

    private void awaitDelivered(String eventId) {
        await().atMost(LIMIT)
                .untilAsserted(() -> assertThat(rows.deliveryStatus(eventId)).isEqualTo("delivered"));
    }

    /** Pays an intent, and gives the ID of its one event. */
    private String paidIntentEvent(String label) {
        String intentId = json(post(
                                INTENTS,
                                "amount=1000&currency=inr&automatic_payment_methods[allow_redirects]=never&metadata[order_id]="
                                        + label)
                        .body())
                .path("id")
                .asString("");
        post(INTENTS + "/" + intentId + "/confirm", "payment_method=pm_card_visa");
        return rows.events(label).getFirst().id();
    }

    private HttpResponse<String> post(String path, String form) {
        HttpResponse<String> reply = new RawStripeHttp(stripeMock).sendWithKey(keys.next(), "POST", path, form);
        assertThat(reply.statusCode()).as(reply.body()).isEqualTo(200);
        return reply;
    }

    /** Sends everything. A test overrides what it needs. */
    private static class StubHook implements DeliveryHook {

        @Override
        public boolean shouldSend(Event event) {
            return true;
        }

        @Override
        public void afterSend(Event event, WebhookSendResult result) {}

        static void assertInTransaction() {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive())
                    .isTrue();
        }
    }
}
