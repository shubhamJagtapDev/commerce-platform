package com.commerce.stripemock.paymentintent;

import static com.commerce.stripemock.support.RawStripeHttp.assertError;
import static com.commerce.stripemock.support.RawStripeHttp.header;
import static com.commerce.stripemock.support.RawStripeHttp.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.commerce.stripemock.support.IdempotencyRows;
import com.commerce.stripemock.support.RawStripeHttp;
import com.commerce.stripemock.support.RowLock;
import com.commerce.stripemock.support.StripeMockTestApplication;
import com.commerce.stripemock.support.StripeRows;
import com.commerce.stripemock.support.TestKeys;
import com.stripe.exception.CardException;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.JsonNode;

/** Confirm an intent: a good card, a decline, and a card that needs an action (spec.md 8.4). */
class ConfirmPaymentIntentTest {

    private static final String PATH = "/v1/payment_intents";
    private static final String VISA = "payment_method=pm_card_visa";
    private static final String DECLINED = "payment_method=pm_card_chargeDeclined";
    private static final String NEEDS_ACTION = "payment_method=pm_card_authenticationRequired";
    private static final String NO_REDIRECTS = "&automatic_payment_methods[allow_redirects]=never";

    private static StripeMockTestApplication stripeMock;
    private static RawStripeHttp http;
    private static IdempotencyRows keyRows;
    private static StripeRows rows;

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
        rows = new StripeRows(stripeMock);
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
                .containsExactly(new StripeRows.ChargeRow(
                        paid.getLatestCharge(), 129_900L, "inr", "succeeded", "pm_card_visa", null, null));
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
        try (RowLock ignored = RowLock.ofIntent(stripeMock, intentId)) {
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
            try (RowLock lock = RowLock.ofIntent(stripeMock, intentId)) {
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
            try (RowLock lock = RowLock.ofIntent(stripeMock, intentId)) {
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

    /** T116-29. The error, the event and a later read all show the same intent. */
    @ParameterizedTest
    @CsvSource({
        "pm_card_chargeDeclined, generic_decline, Your card was declined.",
        "pm_card_visa_chargeDeclined, generic_decline, Your card was declined.",
        "pm_card_visa_chargeDeclinedInsufficientFunds, insufficient_funds, Your card has insufficient funds."
    })
    void aDeclineGives402WithOneFailedChargeAndOneEvent(String card, String declineCode, String message) {
        String intentId = newIntent();

        HttpResponse<String> declined = confirm(keys.next(), intentId, "payment_method=" + card);

        JsonNode error = assertError(declined, 402, "card_error", "card_declined", null);
        assertThat(error.propertyNames()).containsExactly("type", "code", "decline_code", "message", "payment_intent");
        assertThat(error.path("decline_code").asString("")).isEqualTo(declineCode);
        assertThat(error.path("message").asString("")).isEqualTo(message);
        assertThat(header(declined, "Stripe-Should-Retry")).isEqualTo("false");

        JsonNode intent = error.path("payment_intent");
        String chargeId = intent.path("latest_charge").asString("");
        assertThat(intent.path("status").asString("")).isEqualTo("requires_payment_method");
        assertThat(intent.path("amount_received").asLong(-1)).isZero();
        assertThat(intent.path("last_payment_error")).isEqualTo(json("""
                        {"type": "card_error", "code": "card_declined", "decline_code": "%s", "charge": "%s", "message": "%s"}
                        """.formatted(declineCode, chargeId, message)));
        assertThat(rows.charges(intentId))
                .containsExactly(new StripeRows.ChargeRow(
                        chargeId, 129_900L, "inr", "failed", card, "card_declined", declineCode));
        assertThat(rows.events(label)).singleElement().satisfies(event -> {
            assertThat(event.type()).isEqualTo("payment_intent.payment_failed");
            assertThat(json(event.body()).path("data").path("object")).isEqualTo(intent);
        });
        assertThat(read(intentId)).isEqualTo(intent);
    }

    /** T116-29, with the client of the order service. */
    @Test
    void theStripeClientReadsADeclineAsACardException() {
        String intentId = newIntent();
        PaymentIntentConfirmParams params = PaymentIntentConfirmParams.builder()
                .setPaymentMethod("pm_card_visa_chargeDeclinedInsufficientFunds")
                .build();

        CardException declined = catchThrowableOfType(
                CardException.class,
                () -> stripeMock.client().v1().paymentIntents().confirm(intentId, params));

        assertThat(declined.getStatusCode()).isEqualTo(402);
        assertThat(declined.getCode()).isEqualTo("card_declined");
        assertThat(declined.getDeclineCode()).isEqualTo("insufficient_funds");
        PaymentIntent intent = declined.getStripeError().getPaymentIntent();
        assertThat(intent.getId()).isEqualTo(intentId);
        assertThat(intent.getLastPaymentError().getDeclineCode()).isEqualTo("insufficient_funds");
    }

    /** T116-30: the {@code 402} is saved, so the card does not run again. */
    @Test
    void aReplayOfADeclineChargesOnce() {
        String intentId = newIntent();
        String key = keys.next();

        HttpResponse<String> first = confirm(key, intentId, DECLINED);
        HttpResponse<String> second = confirm(key, intentId, DECLINED);

        assertThat(first.statusCode()).as(first.body()).isEqualTo(402);
        assertThat(second.statusCode()).isEqualTo(402);
        assertThat(second.body()).isEqualTo(first.body());
        assertThat(header(second, "Idempotent-Replayed")).isEqualTo("true");
        assertThat(rows.charges(intentId)).hasSize(1);
        assertThat(rows.events(label)).hasSize(1);
    }

    /** T116-31 */
    @Test
    void aDeclinedIntentCanBePaidWithAnotherCard() {
        String intentId = newIntent();
        assertThat(confirm(keys.next(), intentId, DECLINED).statusCode()).isEqualTo(402);

        HttpResponse<String> paid = confirm(keys.next(), intentId, VISA);

        assertThat(paid.statusCode()).as(paid.body()).isEqualTo(200);
        JsonNode intent = json(paid.body());
        assertThat(intent.path("status").asString("")).isEqualTo("succeeded");
        assertNullMember(intent, "last_payment_error");
        assertThat(rows.charges(intentId))
                .extracting(StripeRows.ChargeRow::status)
                .containsExactly("failed", "succeeded");
        assertThat(rows.events(label))
                .extracting(StripeRows.EventRow::type)
                .containsExactly("payment_intent.payment_failed", "payment_intent.succeeded");
    }

    /** T116-32 */
    @Test
    void aCardThatNeedsAnActionMakesNoChargeAndNoEvent() {
        String intentId = newIntent();

        HttpResponse<String> reply = confirm(keys.next(), intentId, NEEDS_ACTION);

        assertThat(reply.statusCode()).as(reply.body()).isEqualTo(200);
        JsonNode intent = json(reply.body());
        assertThat(intent.path("status").asString("")).isEqualTo("requires_action");
        assertThat(intent.path("next_action")).isEqualTo(json("""
                {"type": "use_stripe_sdk", "use_stripe_sdk": {"type": "three_d_secure_redirect"}}
                """));
        assertNullMember(intent, "latest_charge");
        assertNullMember(intent, "last_payment_error");
        assertThat(rows.charges(intentId)).isEmpty();
        assertThat(rows.events(label)).isEmpty();
        assertThat(read(intentId)).isEqualTo(intent);
    }

    /** schema.md 3: {@code requires_action} hides the error of an earlier decline, but the charge stays the latest. */
    @Test
    void aCardThatNeedsAnActionAfterADeclineClearsTheError() {
        String intentId = newIntent();
        confirm(keys.next(), intentId, DECLINED);
        String failedCharge = rows.charges(intentId).getFirst().id();

        JsonNode intent = json(confirm(keys.next(), intentId, NEEDS_ACTION).body());

        assertThat(intent.path("status").asString("")).isEqualTo("requires_action");
        assertThat(intent.path("latest_charge").asString("")).isEqualTo(failedCharge);
        assertNullMember(intent, "last_payment_error");
    }

    /** api.md 3.2: a confirm is allowed from {@code requires_action}, and a decline opens the intent again. */
    @Test
    void aDeclineAfterAnActionGoesBackToRequiresPaymentMethod() {
        String intentId = newIntent();
        confirm(keys.next(), intentId, NEEDS_ACTION);

        HttpResponse<String> declined = confirm(keys.next(), intentId, DECLINED);

        JsonNode intent =
                assertError(declined, 402, "card_error", "card_declined", null).path("payment_intent");
        assertThat(intent.path("status").asString("")).isEqualTo("requires_payment_method");
        assertNullMember(intent, "next_action");
    }

    /** schema.md 3: every reply with the intent shows the last decline, also the error for an unknown card. */
    @Test
    void anUnknownCardAfterADeclineStillShowsTheDecline() {
        String intentId = newIntent();
        confirm(keys.next(), intentId, DECLINED);

        HttpResponse<String> reply = confirm(keys.next(), intentId, "payment_method=pm_card_unknown");

        JsonNode error = assertError(reply, 400, "resource_missing", "payment_method");
        assertThat(error.path("payment_intent")
                        .path("last_payment_error")
                        .path("decline_code")
                        .asString(""))
                .isEqualTo("generic_decline");
        assertThat(error.path("payment_intent")).isEqualTo(read(intentId));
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

    private static JsonNode read(String intentId) {
        return json(http.send("GET", PATH + "/" + intentId, null).body());
    }

    /** An object shows an empty field as {@code null}: the member is there (lld.md 6.2). */
    private static void assertNullMember(JsonNode object, String name) {
        assertThat(object.has(name)).as("%s in %s", name, object).isTrue();
        assertThat(object.path(name).isNull()).as("%s in %s", name, object).isTrue();
    }

    private static HttpResponse<String> confirm(String key, String intentId, String form) {
        return http.sendWithKey(key, "POST", PATH + "/" + intentId + "/confirm", form);
    }
}
