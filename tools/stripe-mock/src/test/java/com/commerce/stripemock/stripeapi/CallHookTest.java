package com.commerce.stripemock.stripeapi;

import static com.commerce.stripemock.support.RawStripeHttp.assertError;
import static com.commerce.stripemock.support.RawStripeHttp.header;
import static com.commerce.stripemock.support.RawStripeHttp.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.commerce.stripemock.support.IdempotencyRows;
import com.commerce.stripemock.support.RawStripeHttp;
import com.commerce.stripemock.support.StripeMockTestApplication;
import com.commerce.stripemock.support.StripeRows;
import com.commerce.stripemock.support.TestKeys;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** What a {@link CallHook} can do to a /v1 call. A stub takes the place of the real hook (lld.md, section 14). */
@ExtendWith(OutputCaptureExtension.class)
class CallHookTest {

    private static final String INTENTS = "/v1/payment_intents";
    private static final String REFUNDS = "/v1/refunds";
    private static final String FAULT_BODY = "{\"error\":{\"type\":\"api_error\",\"message\":\"from the stub\"}}";
    private static final UUID RULE = UUID.fromString("01980000-0000-7000-8000-000000000001");

    private static final StubHook HOOK = new StubHook();
    private static StripeMockTestApplication stripeMock;
    private static RawStripeHttp http;
    private static StripeRows rows;
    private static IdempotencyRows keyRows;

    private final TestKeys keys;

    CallHookTest(TestInfo test) {
        this.keys = new TestKeys(test);
    }

    @BeforeAll
    static void start() {
        stripeMock = StripeMockTestApplication.startWith(CallHook.class, HOOK);
        http = new RawStripeHttp(stripeMock);
        rows = new StripeRows(stripeMock);
        keyRows = new IdempotencyRows(stripeMock);
    }

    @AfterAll
    static void stop() {
        stripeMock.close();
    }

    @BeforeEach
    void resetTheHook() {
        HOOK.reset();
    }

    /** T116-50 */
    @Test
    void aSavedRefusalDoesNoWorkAndIsReplayed() {
        String intentId = newIntent(keys.next());
        String key = keys.next();
        HOOK.decide = call -> new Decision.Refuse(new StripeReply(500, FAULT_BODY, null), true, RULE);
        HttpResponse<String> first = confirm(key, intentId);
        HOOK.reset();
        HttpResponse<String> second = confirm(key, intentId);

        assertThat(first.statusCode()).isEqualTo(500);
        assertThat(first.body()).isEqualTo(FAULT_BODY);
        assertThat(second.statusCode()).isEqualTo(500);
        assertThat(second.body()).isEqualTo(FAULT_BODY);
        assertThat(header(second, "Idempotent-Replayed")).isEqualTo("true");
        assertThat(header(second, "Original-Request")).isEqualTo(header(first, "Request-Id"));
        assertNotConfirmed(intentId);
    }

    /** T116-51 */
    @Test
    void aRefusalThatIsNotSavedDoesNoWorkAndTheSameKeyRunsAgain() {
        String intentId = newIntent(keys.next());
        String key = keys.next();
        HOOK.decide = call -> new Decision.Refuse(new StripeReply(429, FAULT_BODY, null), false, RULE);
        HttpResponse<String> first = confirm(key, intentId);

        assertThat(first.statusCode()).isEqualTo(429);
        assertThat(first.body()).isEqualTo(FAULT_BODY);
        assertThat(keyRows.count(key)).isZero();
        assertNotConfirmed(intentId);

        HOOK.reset();
        HttpResponse<String> second = confirm(key, intentId);

        assertThat(second.statusCode()).as(second.body()).isEqualTo(200);
        assertThat(header(second, "Idempotent-Replayed")).isEmpty();
        assertThat(rows.charges(intentId)).hasSize(1);
    }

    /** T116-52. A {@code GET} has no claim, so there is nothing to save. */
    @Test
    void aGetCanBeRefused() {
        String intentId = newIntent(keys.next());
        HOOK.decide = call -> new Decision.Refuse(new StripeReply(500, FAULT_BODY, null), true, RULE);
        HttpResponse<String> refused = http.send("GET", INTENTS + "/" + intentId, null);
        HOOK.reset();
        HttpResponse<String> next = http.send("GET", INTENTS + "/" + intentId, null);

        assertThat(refused.statusCode()).isEqualTo(500);
        assertThat(refused.body()).isEqualTo(FAULT_BODY);
        assertThat(next.statusCode()).as(next.body()).isEqualTo(200);
    }

    /** T116-53 */
    @Test
    void theSameKeyGets409WhileTheHookWaitsBeforeTheWork() throws Exception {
        String intentId = newIntent(keys.next());
        String key = keys.next();
        Wait wait = new Wait();
        HOOK.decide = call -> {
            wait.hold();
            return Decision.proceed();
        };

        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<HttpResponse<String>> first = threads.submit(() -> confirm(key, intentId));
            try {
                wait.awaitStart();
                assertError(confirm(key, intentId), 409, "idempotency_error", "idempotency_key_in_use", null);
                assertNotConfirmed(intentId);
            } finally {
                wait.end();
            }
            assertThat(first.get().statusCode()).isEqualTo(200);
            HttpResponse<String> afterTheWait = confirm(key, intentId);
            assertThat(afterTheWait.body()).isEqualTo(first.get().body());
            assertThat(header(afterTheWait, "Idempotent-Replayed")).isEqualTo("true");
        }
        assertThat(rows.charges(intentId)).hasSize(1);
    }

    /** T116-54 */
    @Test
    void theChangeIsVisibleWhileTheHookWaitsBeforeTheReply() throws Exception {
        String intentId = newIntent(keys.next());
        String key = keys.next();
        Wait wait = new Wait();
        HOOK.onReply = seen -> {
            if (!seen.result().replayed()) {
                wait.hold();
            }
        };

        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<HttpResponse<String>> first = threads.submit(() -> confirm(key, intentId));
            HttpResponse<String> replay;
            try {
                wait.awaitStart();
                assertThat(rows.intentStatus(intentId)).isEqualTo("succeeded");
                assertThat(rows.charges(intentId)).hasSize(1);
                replay = confirm(key, intentId);
                assertThat(first.isDone()).isFalse();
            } finally {
                wait.end();
            }
            assertThat(header(replay, "Idempotent-Replayed")).isEqualTo("true");
            assertThat(first.get().statusCode()).isEqualTo(200);
            assertThat(replay.body()).isEqualTo(first.get().body());
        }
    }

    /** T116-55 */
    @Test
    void aHookThatFailsBeforeTheReplyDoesNotChangeTheReply(CapturedOutput output) {
        String intentId = newIntent(keys.next());
        String key = keys.next();
        HOOK.onReply = seen -> {
            throw new IllegalStateException("stub: no journal row");
        };

        HttpResponse<String> first = confirm(key, intentId);
        assertThat(output.toString().lines().filter(line -> line.contains("ERROR")))
                .singleElement()
                .asString()
                .contains("The hook before the reply failed");
        HttpResponse<String> replay = confirm(key, intentId);

        assertThat(first.statusCode()).as(first.body()).isEqualTo(200);
        assertThat(json(first.body()).path("status").asString("")).isEqualTo("succeeded");
        assertThat(replay.body()).isEqualTo(first.body());
        assertThat(rows.charges(intentId)).hasSize(1);
        assertThat(output).contains("stub: no journal row");
    }

    /** lld.md 3.2: a hook that fails before the work is an unexpected error, so the key is free again. */
    @Test
    void aHookThatFailsBeforeTheWorkGives500AndReleasesTheKey() {
        String intentId = newIntent(keys.next());
        String key = keys.next();
        HOOK.decide = call -> {
            throw new IllegalStateException("stub: no rule can be read");
        };

        assertError(confirm(key, intentId), 500, "api_error", null, null);
        assertNotConfirmed(intentId);
        assertThat(keyRows.count(key)).isZero();

        HOOK.reset();
        assertThat(confirm(key, intentId).statusCode()).isEqualTo(200);
    }

    /** lld.md 3.1 and 7.1: the operation, the label and the object ID of each endpoint. */
    @Test
    void theHookSeesTheOperationLabelAndObjectOfEachCall() {
        String label = keys.next();
        String refundLabel = keys.next();
        Instant before = Instant.now().minusSeconds(1);

        String intentId = newIntent(label);
        assertSeen(Operation.PAYMENT_INTENT_CREATE, label, intentId);
        http.send("GET", INTENTS + "/" + intentId, null);
        assertSeen(Operation.PAYMENT_INTENT_RETRIEVE, label, intentId);
        confirm(keys.next(), intentId);
        assertSeen(Operation.PAYMENT_INTENT_CONFIRM, label, intentId);
        String refundId = createdId(http.send(
                "POST", REFUNDS, "payment_intent=" + intentId + "&amount=100&metadata[order_id]=not-a-label"));
        assertSeen(Operation.REFUND_CREATE, label, refundId);
        String ownLabelRefundId = createdId(http.send(
                "POST", REFUNDS, "payment_intent=" + intentId + "&amount=100&metadata[scenario]=" + refundLabel));
        assertSeen(Operation.REFUND_CREATE, refundLabel, ownLabelRefundId);
        http.send("GET", REFUNDS + "/" + ownLabelRefundId, null);
        assertSeen(Operation.REFUND_RETRIEVE, refundLabel, ownLabelRefundId);
        http.send("GET", REFUNDS + "?payment_intent=" + intentId, null);
        assertSeen(Operation.REFUND_LIST, label, intentId);

        String openIntentId = newIntent(label);
        http.send("POST", INTENTS + "/" + openIntentId + "/cancel", "");
        assertSeen(Operation.PAYMENT_INTENT_CANCEL, label, openIntentId);

        assertThat(HOOK.seen)
                .allSatisfy(seen -> assertThat(seen.call().arrivedAt()).isBetween(before, Instant.now()));
    }

    /** lld.md 3.1: {@code scenario} wins over {@code order_id}. */
    @Test
    void theScenarioIsTheLabelWhenBothAreSent() {
        String scenario = keys.next();

        createdId(http.send(
                "POST",
                INTENTS,
                "amount=1000&currency=inr&metadata[order_id]=" + keys.next() + "&metadata[scenario]=" + scenario));

        assertThat(HOOK.last().call().label()).isEqualTo(scenario);
    }

    /** lld.md 7.1: a replay uses up no fault rule, but the journal sees it with the ID of the first call. */
    @Test
    void aReplayReachesOnlyTheReplyPosition() {
        String key = keys.next();
        String form = "amount=1000&currency=inr&metadata[order_id]=" + keys.next();
        String intentId = createdId(http.sendWithKey(key, "POST", INTENTS, form));
        http.sendWithKey(key, "POST", INTENTS, form);

        assertThat(HOOK.decisions).hasSize(1);
        assertThat(HOOK.seen).hasSize(2);
        assertThat(HOOK.last().decision()).isNull();
        assertThat(HOOK.last().result()).isEqualTo(new CallResult(200, intentId, true));
    }

    /** lld.md 7.1: the calls that get an error, and the calls that never reach the hook. */
    @Test
    void onlyACallWithGoodParametersReachesTheHook() {
        String key = keys.next();
        String label = keys.next();
        String form = "amount=1000&currency=inr&metadata[order_id]=" + label;
        http.sendWithKey(key, "POST", INTENTS, form);
        HOOK.reset();

        http.sendWithKey(key, "POST", INTENTS, form + "&metadata[note]=other");
        assertThat(HOOK.decisions).isEmpty();
        assertThat(HOOK.last().decision()).isNull();
        assertThat(HOOK.last().result()).isEqualTo(new CallResult(400, null, false));

        http.send("GET", INTENTS + "/pi_unknown", null);
        assertThat(HOOK.decisions).hasSize(1);
        assertThat(HOOK.last().call().label()).isNull();
        assertThat(HOOK.last().result()).isEqualTo(new CallResult(404, "pi_unknown", false));

        HOOK.reset();
        http.send("POST", INTENTS, "currency=inr");
        http.sendAs("Bearer wrong", "GET", INTENTS + "/pi_unknown", null);
        http.send("GET", "/v1/unknown", null);
        assertThat(HOOK.decisions).isEmpty();
        assertThat(HOOK.seen).isEmpty();
    }

    /** lld.md 13: the filter writes the line after the work, so the label must still be there. */
    @Test
    void theLogLineOfACallShowsItsLabel(CapturedOutput output) {
        String label = keys.next();

        String intentId = newIntent(label);
        http.send("GET", INTENTS + "/" + intentId, null);

        // The reply can arrive before the filter has written its line.
        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(output.toString()
                                .lines()
                                .filter(line -> line.contains("GET " + INTENTS + "/" + intentId)))
                        .singleElement()
                        .asString()
                        .contains("label=" + label, "requestId=req_"));
    }

    private static void assertSeen(Operation operation, String label, String objectId) {
        Seen seen = HOOK.last();
        assertThat(seen.call().operation()).isEqualTo(operation);
        assertThat(seen.call().label()).isEqualTo(label);
        assertThat(seen.decision()).isEqualTo(Decision.proceed());
        assertThat(seen.result()).isEqualTo(new CallResult(200, objectId, false));
    }

    private static void assertNotConfirmed(String intentId) {
        assertThat(rows.intentStatus(intentId)).isEqualTo("requires_payment_method");
        assertThat(rows.charges(intentId)).isEmpty();
    }

    private static String newIntent(String label) {
        return createdId(http.send(
                "POST",
                INTENTS,
                "amount=1000&currency=inr&automatic_payment_methods[allow_redirects]=never&metadata[order_id]="
                        + label));
    }

    private static String createdId(HttpResponse<String> reply) {
        assertThat(reply.statusCode()).as(reply.body()).isEqualTo(200);
        return json(reply.body()).path("id").asString("");
    }

    private static HttpResponse<String> confirm(String key, String intentId) {
        return http.sendWithKey(key, "POST", INTENTS + "/" + intentId + "/confirm", "payment_method=pm_card_visa");
    }

    /** One call of {@link CallHook#beforeReply}. */
    private record Seen(StripeCall call, @Nullable Decision decision, CallResult result) {}

    /** Proceeds and records, until a test gives it another behavior. */
    private static final class StubHook implements CallHook {

        private final List<StripeCall> decisions = new CopyOnWriteArrayList<>();
        private final List<Seen> seen = new CopyOnWriteArrayList<>();
        private volatile Function<StripeCall, Decision> decide = call -> Decision.proceed();
        private volatile Consumer<Seen> onReply = reply -> {};

        private void reset() {
            decisions.clear();
            seen.clear();
            decide = call -> Decision.proceed();
            onReply = reply -> {};
        }

        private Seen last() {
            return seen.getLast();
        }

        @Override
        public Decision beforeProcessing(StripeCall call) {
            assertNoTransaction();
            decisions.add(call);
            return decide.apply(call);
        }

        @Override
        public void beforeReply(StripeCall call, @Nullable Decision decision, CallResult result) {
            assertNoTransaction();
            Seen reply = new Seen(call, decision, result);
            seen.add(reply);
            onReply.accept(reply);
        }

        /** An error, not an exception, so that stripe-mock does not catch it and the call fails. */
        private static void assertNoTransaction() {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive())
                    .isFalse();
        }
    }

    /** A wait that the test ends. */
    private static final class Wait {

        private final CountDownLatch started = new CountDownLatch(1);
        private final CountDownLatch ended = new CountDownLatch(1);

        private void hold() {
            started.countDown();
            await(ended);
        }

        private void awaitStart() {
            await(started);
        }

        private void end() {
            ended.countDown();
        }

        private static void await(CountDownLatch latch) {
            try {
                assertThat(latch.await(8, TimeUnit.SECONDS)).isTrue();
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(exception);
            }
        }
    }
}
