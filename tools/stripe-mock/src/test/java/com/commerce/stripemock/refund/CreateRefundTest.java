package com.commerce.stripemock.refund;

import static com.commerce.stripemock.refund.RefundRequests.ok;
import static com.commerce.stripemock.support.RawStripeHttp.assertError;
import static com.commerce.stripemock.support.RawStripeHttp.header;
import static com.commerce.stripemock.support.RawStripeHttp.json;
import static org.assertj.core.api.Assertions.assertThat;

import com.commerce.stripemock.support.IdempotencyRows;
import com.commerce.stripemock.support.RawStripeHttp;
import com.commerce.stripemock.support.RowLock;
import com.commerce.stripemock.support.StripeMockTestApplication;
import com.commerce.stripemock.support.StripeRows;
import com.commerce.stripemock.support.TestKeys;
import com.stripe.exception.StripeException;
import com.stripe.model.Refund;
import com.stripe.param.RefundCreateParams;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;

/** Refund a payment: in full, in parts, never more than the charge (spec.md 8.4). */
class CreateRefundTest {

    private static StripeMockTestApplication stripeMock;
    private static RawStripeHttp http;
    private static IdempotencyRows keyRows;
    private static StripeRows rows;

    private final TestKeys keys;
    private final RefundRequests requests;
    /** The {@code order_id} of the intents of this test. PostgreSQL makes it the label. */
    private final String label;

    CreateRefundTest(TestInfo test) {
        this.keys = new TestKeys(test);
        this.requests = new RefundRequests(http, keys);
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

    /** T116-36: every field of api.md 2.7, in its order. The event shows the same object as the reply. */
    @Test
    void aFullRefundSucceedsWithAllItsFields() {
        String intentId = requests.paidIntent(label, 129_900);
        String chargeId = rows.charges(intentId).getFirst().id();
        String key = keys.next();
        long before = Instant.now().getEpochSecond();

        HttpResponse<String> reply = ok(requests.refund(key, intentId, "&amount=129900&metadata[note]=late"));

        JsonNode refund = json(reply.body());
        assertThat(refund.propertyNames())
                .containsExactly(
                        "id",
                        "object",
                        "amount",
                        "currency",
                        "status",
                        "payment_intent",
                        "charge",
                        "created",
                        "metadata",
                        "failure_reason",
                        "failure_balance_transaction",
                        "pending_reason");
        assertThat(refund.path("id").asString("")).matches("re_[0-9A-Za-z]{24}");
        assertThat(refund.path("object").asString("")).isEqualTo("refund");
        assertThat(refund.path("amount").asLong()).isEqualTo(129_900);
        assertThat(refund.path("currency").asString("")).isEqualTo("inr");
        assertThat(refund.path("status").asString("")).isEqualTo("succeeded");
        assertThat(refund.path("payment_intent").asString("")).isEqualTo(intentId);
        assertThat(refund.path("charge").asString("")).isEqualTo(chargeId);
        assertThat(refund.path("created").asLong())
                .isBetween(before - 5, Instant.now().getEpochSecond() + 5);
        assertThat(refund.path("metadata")).isEqualTo(json("{\"note\":\"late\"}"));
        assertThat(refund.path("failure_reason").isNull()).isTrue();
        assertThat(refund.path("failure_balance_transaction").isNull()).isTrue();
        assertThat(refund.path("pending_reason").isNull()).isTrue();

        assertThat(rows.events(label))
                .extracting(StripeRows.EventRow::type)
                .containsExactly("payment_intent.succeeded", "refund.created");
        JsonNode event = json(rows.events(label).getLast().body());
        assertThat(event.path("data").path("object")).isEqualTo(refund);
        assertThat(event.path("request").path("id").asString("")).isEqualTo(header(reply, "Request-Id"));
        assertThat(event.path("request").path("idempotency_key").asString("")).isEqualTo(key);
        assertThat(rows.intentStatus(intentId)).isEqualTo("succeeded");
    }

    /** T116-36, with the client of the order service. */
    @Test
    void theStripeClientReadsARefund() throws StripeException {
        String intentId = requests.paidIntent(label, 129_900);

        Refund refund = stripeMock
                .client()
                .v1()
                .refunds()
                .create(RefundCreateParams.builder()
                        .setPaymentIntent(intentId)
                        .setAmount(129_900L)
                        .build());

        assertThat(refund.getStatus()).isEqualTo("succeeded");
        assertThat(refund.getAmount()).isEqualTo(129_900L);
        assertThat(refund.getPaymentIntent()).isEqualTo(intentId);
    }

    /** T116-37, the demo of the ticket. The last reply is saved for its key. */
    @Test
    void twoPartRefundsWorkAndTheThirdIsRefused() {
        String intentId = requests.paidIntent(label, 1000);
        String chargeId = rows.charges(intentId).getFirst().id();

        requests.refunded(intentId, "&amount=600");
        requests.refunded(intentId, "&amount=400");
        String key = keys.next();
        HttpResponse<String> third = requests.refund(key, intentId, "&amount=1");
        HttpResponse<String> replayed = requests.refund(key, intentId, "&amount=1");
        HttpResponse<String> withoutAmount = requests.refund(keys.next(), intentId, "");

        JsonNode error = assertError(third, 400, "charge_already_refunded", null);
        assertThat(error.path("message").asString("")).isEqualTo("Charge " + chargeId + " has already been refunded.");
        assertReplay(replayed, third);
        assertError(withoutAmount, 400, "charge_already_refunded", null);
        assertThat(rows.refunds(intentId))
                .extracting(StripeRows.RefundRow::amount)
                .containsExactly(600L, 400L);
        assertThat(rows.events(label))
                .extracting(StripeRows.EventRow::type)
                .containsExactly("payment_intent.succeeded", "refund.created", "refund.created");
    }

    /** T116-38. The largest {@code long} also proves that the check does not overflow. */
    @ParameterizedTest
    @ValueSource(longs = {401, Long.MAX_VALUE})
    void aRefundLargerThanTheRestIsRefusedAndSaved(long amount) {
        String intentId = requests.paidIntent(label, 1000);
        requests.refunded(intentId, "&amount=600");
        String key = keys.next();

        HttpResponse<String> refused = requests.refund(key, intentId, "&amount=" + amount);
        HttpResponse<String> replayed = requests.refund(key, intentId, "&amount=" + amount);

        assertError(refused, 400, null, "amount");
        assertReplay(replayed, refused);
        assertThat(rows.refunds(intentId)).hasSize(1);
    }

    /** T116-38: a missing amount means what is left, and not the full charge. */
    @ParameterizedTest(name = "after a refund of {0}")
    @CsvSource({"0, 1000", "600, 400"})
    void withNoAmountTheRestIsRefunded(long refundedBefore, long rest) {
        String intentId = requests.paidIntent(label, 1000);
        if (refundedBefore > 0) {
            requests.refunded(intentId, "&amount=" + refundedBefore);
        }

        JsonNode refund = requests.refunded(intentId, "");

        assertThat(refund.path("amount").asLong()).isEqualTo(rest);
    }

    /** T116-39 */
    @Test
    void anAmountOfZeroIsRefusedAndOneWorks() {
        String intentId = requests.paidIntent(label, 1000);
        String key = keys.next();

        JsonNode error =
                assertError(requests.refund(key, intentId, "&amount=0"), 400, "parameter_invalid_integer", "amount");

        assertThat(error.path("message").asString("")).isEqualTo("This value must be greater than or equal to 1.");
        assertThat(keyRows.count(key)).isZero();
        assertThat(ok(requests.refund(key, intentId, "&amount=1")).body()).contains("\"amount\":1,");
    }

    /** T116-40: the four states with no successful charge. */
    @ParameterizedTest
    @ValueSource(strings = {"new", "declined", "canceled", "requires_action"})
    void anIntentWithNoSuccessfulChargeCannotBeRefunded(String state) {
        String intentId = requests.newIntent(label, 1000);
        switch (state) {
            case "declined" -> requests.confirm(intentId, "pm_card_chargeDeclined");
            case "canceled" -> ok(requests.cancel(intentId));
            case "requires_action" -> ok(requests.confirm(intentId, "pm_card_authenticationRequired"));
            default -> {}
        }
        String key = keys.next();

        JsonNode error = assertError(requests.refund(key, intentId, ""), 400, null, null);

        assertThat(error.path("message").asString(""))
                .isEqualTo("This PaymentIntent (" + intentId + ") does not have a successful charge to refund.");
        assertThat(keyRows.count(key)).isZero();
        assertThat(rows.refunds(intentId)).isEmpty();
    }

    /** T116-40: the refusal is not saved. The declined charge is also there, and must not be the one to refund. */
    @Test
    void theSameKeyWorksAfterThePayment() {
        String intentId = requests.newIntent(label, 1000);
        requests.confirm(intentId, "pm_card_chargeDeclined");
        String key = keys.next();
        assertError(requests.refund(key, intentId, ""), 400, null, null);
        ok(requests.confirm(intentId, "pm_card_visa"));

        HttpResponse<String> refunded = ok(requests.refund(key, intentId, ""));

        assertThat(header(refunded, "Idempotent-Replayed")).isEmpty();
        assertThat(json(refunded.body()).path("charge").asString(""))
                .isEqualTo(rows.charges(intentId).getLast().id());
    }

    /** T116-41 */
    @Test
    void aRefundOfAnUnknownIntentIsNotSaved() {
        String key = keys.next();

        JsonNode error = assertError(requests.refund(key, "pi_missing", ""), 404, "resource_missing", "id");

        assertThat(error.path("message").asString("")).isEqualTo("No such payment_intent: 'pi_missing'");
        assertThat(keyRows.count(key)).isZero();
    }

    /**
     * T116-42. Both calls wait for the charge before the test releases it, so they really meet. PostgreSQL gives the
     * row to the call that waited first.
     */
    @Test
    void ofTwoRefundsAtTheSameMomentOnlyOneFits() throws Exception {
        String intentId = requests.paidIntent(label, 1000);
        String chargeId = rows.charges(intentId).getFirst().id();

        HttpResponse<String> won;
        HttpResponse<String> lost;
        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<HttpResponse<String>> first;
            Future<HttpResponse<String>> second;
            try (RowLock lock = RowLock.ofCharge(stripeMock, chargeId)) {
                first = threads.submit(() -> requests.refund(keys.next(), intentId, "&amount=600"));
                lock.awaitWaitingCalls(1);
                second = threads.submit(() -> requests.refund(keys.next(), intentId, "&amount=600"));
                lock.awaitWaitingCalls(2);
            }
            won = first.get();
            lost = second.get();
        }

        ok(won);
        assertError(lost, 400, null, "amount");
        assertThat(rows.refunds(intentId))
                .extracting(StripeRows.RefundRow::amount)
                .containsExactly(600L);
        assertThat(rows.events(label))
                .extracting(StripeRows.EventRow::type)
                .containsExactly("payment_intent.succeeded", "refund.created");
    }

    /** The same key refunds once. */
    @Test
    void aReplayOfARefundRefundsOnce() {
        String intentId = requests.paidIntent(label, 1000);
        String key = keys.next();

        HttpResponse<String> first = ok(requests.refund(key, intentId, "&amount=600"));
        HttpResponse<String> second = requests.refund(key, intentId, "&amount=600");

        assertReplay(second, first);
        assertThat(rows.refunds(intentId)).hasSize(1);
        assertThat(rows.events(label)).hasSize(2);
    }

    /** api.md 3.5, check 5. The test makes the refund fail, because the refund timer comes with COM-148. */
    @Test
    void afterAFailedRefundTheChargeCannotBeRefunded() {
        String intentId = requests.paidIntent(label, 1000);
        String chargeId = rows.charges(intentId).getFirst().id();
        String refundId = requests.refunded(intentId, "&amount=600").path("id").asString("");
        rows.failRefund(refundId);
        String key = keys.next();

        HttpResponse<String> refused = requests.refund(key, intentId, "&amount=100");
        HttpResponse<String> replayed = requests.refund(key, intentId, "&amount=100");

        JsonNode error = assertError(refused, 400, null, null);
        assertThat(error.path("message").asString(""))
                .isEqualTo("A previous attempt to refund charge " + chargeId + " failed.");
        assertReplay(replayed, refused);
        assertThat(rows.refunds(intentId)).hasSize(1);
    }

    /** T116-44: only {@code scenario} is a label of the refund itself. An {@code order_id} on it is plain metadata. */
    @ParameterizedTest(name = "metadata {0}")
    @CsvSource(
            nullValues = "none",
            value = {"none, false", "order_id, false", "scenario, true"})
    void theLabelIsTheOwnScenarioElseTheLabelOfTheIntent(@Nullable String metadataKey, boolean ownLabel) {
        String intentId = requests.paidIntent(label, 1000);
        String value = keys.next();
        String expected = ownLabel ? value : label;

        requests.refunded(intentId, metadataKey == null ? "" : "&metadata[" + metadataKey + "]=" + value);

        assertThat(rows.refunds(intentId))
                .extracting(StripeRows.RefundRow::scenarioLabel)
                .containsExactly(expected);
        assertThat(rows.events(expected)).extracting(StripeRows.EventRow::type).contains("refund.created");
    }

    /** T116-05 to T116-07 for refund create (api.md 2.2, 2.3 and 3.5). The intent does not exist. */
    @ParameterizedTest(name = "{0}: {1} {2}")
    @CsvSource(
            nullValues = "none",
            value = {
                "amount=100, parameter_missing, payment_intent",
                "amount=0, parameter_missing, payment_intent",
                "payment_intent=pi_missing&amount=0, parameter_invalid_integer, amount",
                "payment_intent=pi_missing&amount=-1, parameter_invalid_integer, amount",
                "payment_intent=pi_missing&amount=1.5, parameter_invalid_integer, amount",
                "payment_intent=pi_missing&amount=99999999999999999999, parameter_invalid_integer, amount",
                "zzz=1, parameter_unknown, zzz",
                "reason=duplicate&zzz=1, parameter_unknown, zzz",
                "payment_intent=pi_missing&reason=duplicate, none, reason",
                "charge=ch_1, none, charge"
            })
    void aBadParameterOfCreateGives400(String form, @Nullable String code, String param) {
        assertError(http.send("POST", RefundRequests.REFUNDS, form), 400, code, param);
    }

    /** T116-07 for refund create. */
    @ParameterizedTest
    @ValueSource(strings = {"charge=ch_1", "reason=duplicate"})
    void anUnsupportedFeatureOfCreateIsRefusedByName(String parameter) {
        HttpResponse<String> reply =
                http.send("POST", RefundRequests.REFUNDS, "payment_intent=pi_missing&" + parameter);

        assertThat(json(reply.body()).path("error").path("message").asString(""))
                .startsWith("stripe-mock does not support " + parameter)
                .contains("api.md");
    }

    /** T116-05 for refund create: metadata over its limits. The intent does not exist. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("metadataOverALimit")
    void metadataOverALimitGives400(String limit, String metadata) {
        assertError(requests.refund(keys.next(), "pi_missing", "&" + metadata), 400, null, "metadata");
    }

    private static Stream<Arguments> metadataOverALimit() {
        String keys51 =
                IntStream.range(0, 51).mapToObj(i -> "metadata[k" + i + "]=v").collect(Collectors.joining("&"));
        return Stream.of(
                Arguments.of("51 keys", keys51),
                Arguments.of("a key of 41 characters", "metadata[" + "k".repeat(41) + "]=v"),
                Arguments.of("a value of 501 characters", "metadata[k]=" + "v".repeat(501)));
    }

    private static void assertReplay(HttpResponse<String> replayed, HttpResponse<String> first) {
        assertThat(replayed.statusCode()).isEqualTo(first.statusCode());
        assertThat(replayed.body()).isEqualTo(first.body());
        assertThat(header(replayed, "Idempotent-Replayed")).isEqualTo("true");
    }
}
