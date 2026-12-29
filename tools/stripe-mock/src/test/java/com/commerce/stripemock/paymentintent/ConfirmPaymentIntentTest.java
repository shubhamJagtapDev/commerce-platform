package com.commerce.stripemock.paymentintent;

import static com.commerce.stripemock.support.RawStripeHttp.assertError;
import static com.commerce.stripemock.support.RawStripeHttp.header;
import static com.commerce.stripemock.support.RawStripeHttp.json;
import static org.assertj.core.api.Assertions.assertThat;

import com.commerce.stripemock.support.IdempotencyRows;
import com.commerce.stripemock.support.IntentLock;
import com.commerce.stripemock.support.RawStripeHttp;
import com.commerce.stripemock.support.StripeMockTestApplication;
import com.commerce.stripemock.support.TestKeys;
import com.stripe.exception.StripeException;
import com.stripe.model.PaymentIntent;
import com.stripe.param.PaymentIntentConfirmParams;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import tools.jackson.databind.JsonNode;

/** Pay with a good card (spec.md 8.4). */
class ConfirmPaymentIntentTest {

    private static final String PATH = "/v1/payment_intents";
    private static final String VISA = "payment_method=pm_card_visa";
    private static final String NO_REDIRECTS = "&automatic_payment_methods[allow_redirects]=never";

    private static StripeMockTestApplication stripeMock;
    private static RawStripeHttp http;
    private static IdempotencyRows keyRows;
    private static PaymentRows rows;

    private final TestKeys keys;
    /** The {@code order_id} of the intents of this test. PostgreSQL makes it the label. */
    private final String label;

    ConfirmPaymentIntentTest(TestInfo test) {
        this.keys = new TestKeys(test);
        this.label = keys.next();
    }

    @BeforeAll
    static void start() {
        stripeMock = StripeMockTestApplication.start();
        http = new RawStripeHttp(stripeMock);
        keyRows = new IdempotencyRows(stripeMock);
        rows = new PaymentRows(stripeMock);
    }

    @AfterAll
    static void stop() {
        stripeMock.close();
    }

    /** T116-23, with the client of the order service. */
    @Test
    void aGoodCardPaysTheIntentWithOneCharge() throws StripeException {
        String intentId = newIntent();

        PaymentIntent paid = stripeMock
                .client()
                .v1()
                .paymentIntents()
                .confirm(
                        intentId,
                        PaymentIntentConfirmParams.builder()
                                .setPaymentMethod("pm_card_visa")
                                .build());

        assertThat(paid.getId()).isEqualTo(intentId);
        assertThat(paid.getStatus()).isEqualTo("succeeded");
        assertThat(paid.getAmountReceived()).isEqualTo(129_900L);
        assertThat(paid.getLatestCharge()).matches("ch_[0-9A-Za-z]{24}");
        assertThat(paid.getLastPaymentError()).isNull();
        assertThat(paid.getMetadata()).containsEntry("order_id", label);
        assertThat(rows.charges(intentId))
                .containsExactly(new PaymentRows.ChargeRow(
                        paid.getLatestCharge(), 129_900L, "inr", "succeeded", "pm_card_visa"));
    }

    /** T116-23: a later read shows the change, so it is in the table and not only in the reply. */
    @Test
    void retrieveAfterAConfirmGivesTheSameObject() {
        String intentId = newIntent();

        HttpResponse<String> paid = confirm(keys.next(), intentId, VISA);
        HttpResponse<String> read = http.send("GET", PATH + "/" + intentId, null);

        assertThat(paid.statusCode()).as(paid.body()).isEqualTo(200);
        assertThat(json(read.body())).isEqualTo(json(paid.body()));
    }

    /** T116-23: the same key gives the same reply, and no second charge or event. */
    @Test
    void aReplayOfAConfirmChargesOnce() {
        String intentId = newIntent();
        String key = keys.next();

        HttpResponse<String> first = confirm(key, intentId, VISA);
        HttpResponse<String> second = confirm(key, intentId, VISA);

        assertThat(first.statusCode()).as(first.body()).isEqualTo(200);
        assertThat(second.body()).isEqualTo(first.body());
        assertThat(header(second, "Idempotent-Replayed")).isEqualTo("true");
        assertThat(rows.charges(intentId)).hasSize(1);
        assertThat(rows.events(label)).hasSize(1);
    }

    /** T116-24 */
    @Test
    void aReplayOfTheCreateStillShowsTheFirstBody() {
        String createKey = keys.next();
        HttpResponse<String> created = http.sendWithKey(createKey, "POST", PATH, createForm(NO_REDIRECTS));
        String intentId = idOf(created);
        assertThat(confirm(keys.next(), intentId, VISA).statusCode()).isEqualTo(200);

        HttpResponse<String> replayed = http.sendWithKey(createKey, "POST", PATH, createForm(NO_REDIRECTS));

        assertThat(replayed.body()).isEqualTo(created.body());
        assertThat(header(replayed, "Idempotent-Replayed")).isEqualTo("true");
        assertThat(rows.intentStatus(intentId)).isEqualTo("succeeded");
    }

    /** T116-25 */
    @Test
    void aConfirmWritesOneEventWithTheObjectOfTheReply() {
        String intentId = newIntent();
        String key = keys.next();
        long before = Instant.now().getEpochSecond();

        HttpResponse<String> paid = confirm(key, intentId, VISA);

        assertThat(paid.statusCode()).as(paid.body()).isEqualTo(200);
        assertThat(rows.events(label)).singleElement().satisfies(row -> {
            JsonNode event = json(row.body());
            assertThat(event.propertyNames())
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
            assertThat(row.id()).matches("evt_[0-9A-Za-z]{24}");
            assertThat(row.type()).isEqualTo("payment_intent.succeeded");
            assertThat(event.path("id").asString("")).isEqualTo(row.id());
            assertThat(event.path("object").asString("")).isEqualTo("event");
            assertThat(event.path("api_version").asString("")).isEqualTo("2025-12-15.clover");
            assertThat(event.path("created").asLong())
                    .isBetween(before - 5, Instant.now().getEpochSecond() + 5);
            assertThat(event.path("data").propertyNames()).containsExactly("object");
            assertThat(event.path("data").path("object")).isEqualTo(json(paid.body()));
            assertThat(event.path("livemode").asBoolean(true)).isFalse();
            assertThat(event.path("pending_webhooks").asInt()).isEqualTo(1);
            assertThat(event.path("request").path("id").asString("")).isEqualTo(header(paid, "Request-Id"));
            assertThat(event.path("request").path("idempotency_key").asString(""))
                    .isEqualTo(key);
            assertThat(event.path("type").asString("")).isEqualTo("payment_intent.succeeded");
        });
    }

    /** T116-25: api.md 5.1, "its key or null". */
    @Test
    void theEventOfAConfirmWithoutAKeyHasANullKey() {
        String intentId = newIntent();

        HttpResponse<String> paid = http.send("POST", PATH + "/" + intentId + "/confirm", VISA);

        assertThat(paid.statusCode()).as(paid.body()).isEqualTo(200);
        assertThat(rows.events(label)).singleElement().satisfies(row -> {
            JsonNode request = json(row.body()).path("request");
            assertThat(request.path("id").asString("")).isEqualTo(header(paid, "Request-Id"));
            assertThat(request.has("idempotency_key")).isTrue();
            assertThat(request.path("idempotency_key").isNull()).isTrue();
        });
    }

    /** T116-17 */
    @Test
    void aConfirmOfAnUnknownIntentIsNotSaved() {
        String key = keys.next();

        HttpResponse<String> first = confirm(key, "pi_missing", VISA);
        HttpResponse<String> second = confirm(key, "pi_missing", VISA);

        assertError(first, 404, "resource_missing", "intent");
        assertError(second, 404, "resource_missing", "intent");
        assertThat(header(second, "Idempotent-Replayed")).isEmpty();
        assertThat(keyRows.count(key)).isZero();
    }

    /** T116-27 */
    @Test
    void anUnknownCardGivesTheIntentAndIsNotSaved() {
        HttpResponse<String> created = http.send("POST", PATH, createForm(NO_REDIRECTS));
        String key = keys.next();

        HttpResponse<String> reply = confirm(key, idOf(created), "payment_method=pm_card_unknown");

        JsonNode error = assertError(reply, 400, "resource_missing", "payment_method");
        assertThat(error.path("message").asString("")).isEqualTo("No such PaymentMethod: 'pm_card_unknown'");
        assertThat(error.path("payment_intent")).isEqualTo(json(created.body()));
        assertThat(keyRows.count(key)).isZero();
        assertThat(rows.charges(idOf(created))).isEmpty();
        assertThat(rows.events(label)).isEmpty();
    }

    /** T116-27: api.md 3.2 checks the card (3) before the status (4). */
    @Test
    void anUnknownCardIsReportedBeforeAPaidIntent() {
        String intentId = newIntent();
        confirm(keys.next(), intentId, VISA);

        HttpResponse<String> reply = confirm(keys.next(), intentId, "payment_method=pm_card_unknown");

        assertError(reply, 400, "resource_missing", "payment_method");
    }

    /** api.md 3.2, check 4: the reply holds the intent, and it is saved for the key. */
    @Test
    void aSecondConfirmOfAPaidIntentIsRefusedAndSaved() {
        String intentId = newIntent();
        HttpResponse<String> paid = confirm(keys.next(), intentId, VISA);
        String key = keys.next();

        HttpResponse<String> refused = confirm(key, intentId, VISA);
        HttpResponse<String> replayed = confirm(key, intentId, VISA);

        JsonNode error = assertError(refused, 400, "payment_intent_unexpected_state", null);
        assertThat(error.path("payment_intent")).isEqualTo(json(paid.body()));
        assertThat(header(refused, "Stripe-Should-Retry")).isEqualTo("false");
        assertThat(replayed.body()).isEqualTo(refused.body());
        assertThat(header(replayed, "Idempotent-Replayed")).isEqualTo("true");
        assertThat(rows.charges(intentId)).hasSize(1);
        assertThat(rows.events(label)).hasSize(1);
    }

    /** T116-28. api.md 3.2, check 5: the {@code 400} is saved, so the second try needs another key. */
    @Test
    void anIntentThatAllowsRedirectsNeedsAReturnUrl() {
        String intentId = idOf(http.send("POST", PATH, createForm("")));
        String key = keys.next();

        HttpResponse<String> refused = confirm(key, intentId, VISA);
        HttpResponse<String> replayed = confirm(key, intentId, VISA);
        HttpResponse<String> paid =
                confirm(keys.next(), intentId, VISA + "&return_url=https%3A%2F%2Fshop.example%2Freturn");

        assertError(refused, 400, null, null);
        assertThat(replayed.body()).isEqualTo(refused.body());
        assertThat(header(replayed, "Idempotent-Replayed")).isEqualTo("true");
        assertThat(paid.statusCode()).as(paid.body()).isEqualTo(200);
        assertThat(json(paid.body()).path("status").asString("")).isEqualTo("succeeded");
        assertThat(rows.charges(intentId)).hasSize(1);
    }

    /** T116-21. The lock is held until the confirm gives up after 3 s. */
    @Test
    void aLockWaitOverTheLimitGives500AndReleasesTheKey() throws Exception {
        String intentId = newIntent();
        String key = keys.next();

        HttpResponse<String> failed;
        try (IntentLock ignored = IntentLock.hold(stripeMock, intentId)) {
            failed = confirm(key, intentId, VISA);
        }
        int keysAfterTheError = keyRows.count(key);
        HttpResponse<String> retried = confirm(key, intentId, VISA);

        assertError(failed, 500, "api_error", null, null);
        assertThat(keysAfterTheError).isZero();
        assertThat(retried.statusCode()).as(retried.body()).isEqualTo(200);
        assertThat(header(retried, "Idempotent-Replayed")).isEmpty();
        assertThat(rows.charges(intentId)).hasSize(1);
        assertThat(rows.events(label)).hasSize(1);
    }

    /** T116-22: no change may exist without its saved reply. */
    @Test
    void aConfirmWhoseClaimIsGoneChangesNothing() throws Exception {
        String intentId = newIntent();
        String key = keys.next();

        HttpResponse<String> reply;
        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<HttpResponse<String>> running;
            try (IntentLock lock = IntentLock.hold(stripeMock, intentId)) {
                running = threads.submit(() -> confirm(key, intentId, VISA));
                lock.awaitWaitingCalls(1);
                assertThat(keyRows.deleteClaim(key)).isEqualTo(1);
            }
            reply = running.get();
        }

        assertError(reply, 500, "api_error", null, null);
        assertThat(rows.intentStatus(intentId)).isEqualTo("requires_payment_method");
        assertThat(rows.charges(intentId)).isEmpty();
        assertThat(rows.events(label)).isEmpty();
    }

    /** T116-26. Both calls wait before the lock is released, so they really meet. */
    @Test
    void twoConfirmsAtTheSameMomentChargeOnce() throws Exception {
        String intentId = newIntent();

        List<HttpResponse<String>> replies;
        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<HttpResponse<String>> one;
            Future<HttpResponse<String>> two;
            try (IntentLock lock = IntentLock.hold(stripeMock, intentId)) {
                one = threads.submit(() -> confirm(keys.next(), intentId, VISA));
                two = threads.submit(() -> confirm(keys.next(), intentId, VISA));
                lock.awaitWaitingCalls(2);
            }
            replies = List.of(one.get(), two.get());
        }

        assertThat(replies).extracting(HttpResponse::statusCode).containsExactlyInAnyOrder(200, 400);
        HttpResponse<String> refused = replies.stream()
                .filter(reply -> reply.statusCode() == 400)
                .findFirst()
                .orElseThrow();
        assertError(refused, 400, "payment_intent_unexpected_state", null);
        assertThat(rows.charges(intentId)).hasSize(1);
        assertThat(rows.events(label)).hasSize(1);
    }

    /** An open intent that needs no {@code return_url}, as the order service creates it. */
    private String newIntent() {
        return idOf(http.send("POST", PATH, createForm(NO_REDIRECTS)));
    }

    private String createForm(String more) {
        return "amount=129900&currency=inr&metadata[order_id]=" + label + more;
    }

    private static String idOf(HttpResponse<String> created) {
        assertThat(created.statusCode()).as(created.body()).isEqualTo(200);
        return json(created.body()).path("id").asString("");
    }

    private static HttpResponse<String> confirm(String key, String intentId, String form) {
        return http.sendWithKey(key, "POST", PATH + "/" + intentId + "/confirm", form);
    }
}
