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
import com.stripe.exception.InvalidRequestException;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;

/** Cancel an open intent, refuse a closed one, and the race with a confirm (spec.md 8.4). */
class CancelPaymentIntentTest {

    private static final String PATH = "/v1/payment_intents";
    private static final String VISA = "payment_method=pm_card_visa";
    private static final String DECLINED = "payment_method=pm_card_chargeDeclined";
    private static final String NEEDS_ACTION = "payment_method=pm_card_authenticationRequired";
    private static final String NO_REASON = "";

    private static StripeMockTestApplication stripeMock;
    private static RawStripeHttp http;
    private static IdempotencyRows keyRows;
    private static StripeRows rows;

    private final TestKeys keys;
    /** The {@code order_id} of the intents of this test. PostgreSQL makes it the label. */
    private final String label;

    CancelPaymentIntentTest(TestInfo test) {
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

    /** T116-34, with each reason of api.md 3.4. The reply, the event and a later read show the same intent. */
    @ParameterizedTest
    @ValueSource(strings = {"duplicate", "fraudulent", "requested_by_customer", "abandoned"})
    void anOpenIntentIsCanceledWithItsReason(String reason) {
        String intentId = newIntent();
        long before = Instant.now().getEpochSecond();

        HttpResponse<String> canceled = cancel(keys.next(), intentId, "cancellation_reason=" + reason);

        assertThat(canceled.statusCode()).as(canceled.body()).isEqualTo(200);
        JsonNode intent = json(canceled.body());
        assertThat(intent.path("status").asString("")).isEqualTo("canceled");
        assertThat(intent.path("canceled_at").asLong())
                .isBetween(before - 5, Instant.now().getEpochSecond() + 5);
        assertThat(intent.path("cancellation_reason").asString("")).isEqualTo(reason);
        assertThat(intent.path("amount_received").asLong(-1)).isZero();
        assertNullMember(intent, "latest_charge");
        assertNullMember(intent, "last_payment_error");
        assertThat(rows.charges(intentId)).isEmpty();
        assertThat(rows.events(label)).singleElement().satisfies(event -> {
            assertThat(event.type()).isEqualTo("payment_intent.canceled");
            assertThat(json(event.body()).path("data").path("object")).isEqualTo(intent);
        });
        assertThat(read(intentId)).isEqualTo(intent);
    }

    /** T116-34: the cancel clears the error, but the failed charge stays the latest (seen in Stripe test mode). */
    @Test
    void aCancelAfterADeclineClearsTheError() {
        String intentId = newIntent();
        assertThat(confirm(keys.next(), intentId, DECLINED).statusCode()).isEqualTo(402);
        String failedCharge = rows.charges(intentId).getFirst().id();

        HttpResponse<String> canceled = cancel(keys.next(), intentId, NO_REASON);

        assertThat(canceled.statusCode()).as(canceled.body()).isEqualTo(200);
        JsonNode intent = json(canceled.body());
        assertThat(intent.path("status").asString("")).isEqualTo("canceled");
        assertThat(intent.path("canceled_at").asLong()).isPositive();
        assertThat(intent.path("latest_charge").asString("")).isEqualTo(failedCharge);
        assertNullMember(intent, "last_payment_error");
        assertNullMember(intent, "cancellation_reason");
        assertThat(rows.events(label))
                .extracting(StripeRows.EventRow::type)
                .containsExactly("payment_intent.payment_failed", "payment_intent.canceled");
        assertThat(read(intentId)).isEqualTo(intent);
    }

    /** T116-34 */
    @Test
    void aCancelAfterAnActionClearsTheNextAction() {
        String intentId = newIntent();
        assertThat(confirm(keys.next(), intentId, NEEDS_ACTION).statusCode()).isEqualTo(200);

        HttpResponse<String> canceled = cancel(keys.next(), intentId, "cancellation_reason=abandoned");

        assertThat(canceled.statusCode()).as(canceled.body()).isEqualTo(200);
        JsonNode intent = json(canceled.body());
        assertThat(intent.path("status").asString("")).isEqualTo("canceled");
        assertThat(intent.path("canceled_at").asLong()).isPositive();
        assertThat(intent.path("cancellation_reason").asString("")).isEqualTo("abandoned");
        assertNullMember(intent, "last_payment_error");
        assertNullMember(intent, "next_action");
        assertThat(rows.events(label)).extracting(StripeRows.EventRow::type).containsExactly("payment_intent.canceled");
    }

    /** api.md 3.4: the {@code 200} is saved, so the same key cancels once. */
    @Test
    void aReplayOfACancelWritesOneEvent() {
        String intentId = newIntent();
        String key = keys.next();

        HttpResponse<String> first = cancel(key, intentId, NO_REASON);
        HttpResponse<String> second = cancel(key, intentId, NO_REASON);

        assertThat(first.statusCode()).as(first.body()).isEqualTo(200);
        assertThat(second.statusCode()).isEqualTo(200);
        assertThat(second.body()).isEqualTo(first.body());
        assertThat(header(second, "Idempotent-Replayed")).isEqualTo("true");
        assertThat(rows.events(label)).hasSize(1);
    }

    /** api.md 3.4 */
    @Test
    void aCancelOfAnUnknownIntentIsNotSaved() {
        String key = keys.next();

        HttpResponse<String> reply = cancel(key, "pi_missing", NO_REASON);

        JsonNode error = assertError(reply, 404, "resource_missing", "intent");
        assertThat(error.path("message").asString("")).isEqualTo("No such payment_intent: 'pi_missing'");
        assertThat(keyRows.count(key)).isZero();
    }

    /**
     * T116-35: the {@code 400} holds the current intent, is saved, and changes nothing. {@code ConfirmPaymentIntentTest}
     * has the fourth case, a confirm of a paid intent.
     */
    @ParameterizedTest(name = "{0} after {1}")
    @CsvSource({"cancel, confirm, succeeded", "cancel, cancel, canceled", "confirm, cancel, canceled"})
    void aClosedIntentRefusesTheCall(String refusedAction, String closingAction, String status) {
        String intentId = newIntent();
        HttpResponse<String> closed = act(closingAction, keys.next(), intentId);
        assertThat(closed.statusCode()).as(closed.body()).isEqualTo(200);
        int charges = rows.charges(intentId).size();
        String key = keys.next();

        HttpResponse<String> refused = act(refusedAction, key, intentId);
        HttpResponse<String> replayed = act(refusedAction, key, intentId);

        JsonNode error = assertError(refused, 400, "payment_intent_unexpected_state", null);
        assertThat(error.path("payment_intent").path("status").asString("")).isEqualTo(status);
        assertThat(error.path("payment_intent")).isEqualTo(json(closed.body()));
        assertThat(replayed.body()).isEqualTo(refused.body());
        assertThat(header(replayed, "Idempotent-Replayed")).isEqualTo("true");
        assertThat(read(intentId)).isEqualTo(json(closed.body()));
        assertThat(rows.charges(intentId)).hasSize(charges);
        assertThat(rows.events(label)).hasSize(1);
    }

    /** T116-35, with the client of the order service: it reads the state of a refused cancel from the error. */
    @Test
    void theStripeClientReadsThatTheIntentIsAlreadyPaid() {
        String intentId = newIntent();
        assertThat(confirm(keys.next(), intentId, VISA).statusCode()).isEqualTo(200);

        InvalidRequestException refused = catchThrowableOfType(
                InvalidRequestException.class,
                () -> stripeMock.client().v1().paymentIntents().cancel(intentId));

        assertThat(refused.getStatusCode()).isEqualTo(400);
        assertThat(refused.getCode()).isEqualTo("payment_intent_unexpected_state");
        assertThat(refused.getStripeError().getPaymentIntent().getStatus()).isEqualTo("succeeded");
    }

    /**
     * T116-33, in both orders. Both calls wait for the row before the test releases it, so they really meet. PostgreSQL
     * gives the row to the call that waited first.
     */
    @ParameterizedTest(name = "{0} first")
    @CsvSource({
        "confirm, cancel, succeeded, 1, payment_intent.succeeded",
        "cancel, confirm, canceled, 0, payment_intent.canceled"
    })
    void ofACancelAndAConfirmAtTheSameMomentTheFirstWins(
            String firstAction, String secondAction, String status, int charges, String eventType) throws Exception {
        String intentId = newIntent();

        HttpResponse<String> won;
        HttpResponse<String> lost;
        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<HttpResponse<String>> first;
            Future<HttpResponse<String>> second;
            try (RowLock lock = RowLock.ofIntent(stripeMock, intentId)) {
                first = threads.submit(() -> act(firstAction, keys.next(), intentId));
                lock.awaitWaitingCalls(1);
                second = threads.submit(() -> act(secondAction, keys.next(), intentId));
                lock.awaitWaitingCalls(2);
            }
            won = first.get();
            lost = second.get();
        }

        assertThat(won.statusCode()).as(won.body()).isEqualTo(200);
        assertThat(json(won.body()).path("status").asString("")).isEqualTo(status);
        JsonNode error = assertError(lost, 400, "payment_intent_unexpected_state", null);
        assertThat(error.path("payment_intent")).isEqualTo(json(won.body()));
        assertThat(rows.intentStatus(intentId)).isEqualTo(status);
        assertThat(rows.charges(intentId)).hasSize(charges);
        assertThat(rows.events(label)).extracting(StripeRows.EventRow::type).containsExactly(eventType);
    }

    /** An open intent that needs no {@code return_url}, as the order service creates it. */
    private String newIntent() {
        HttpResponse<String> created = http.send(
                "POST",
                PATH,
                "amount=129900&currency=inr&automatic_payment_methods[allow_redirects]=never&metadata[order_id]="
                        + label);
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

    /** A cancel with no reason, or a confirm with a good card. */
    private static HttpResponse<String> act(String action, String key, String intentId) {
        return switch (action) {
            case "cancel" -> cancel(key, intentId, NO_REASON);
            case "confirm" -> confirm(key, intentId, VISA);
            default -> throw new IllegalArgumentException(action);
        };
    }

    private static HttpResponse<String> cancel(String key, String intentId, String form) {
        return http.sendWithKey(key, "POST", PATH + "/" + intentId + "/cancel", form);
    }

    private static HttpResponse<String> confirm(String key, String intentId, String form) {
        return http.sendWithKey(key, "POST", PATH + "/" + intentId + "/confirm", form);
    }
}
