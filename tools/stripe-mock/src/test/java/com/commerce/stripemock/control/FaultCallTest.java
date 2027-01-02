package com.commerce.stripemock.control;

import static com.commerce.stripemock.support.RawStripeHttp.assertError;
import static com.commerce.stripemock.support.RawStripeHttp.header;
import static com.commerce.stripemock.support.RawStripeHttp.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commerce.stripemock.support.ControlHttp;
import com.commerce.stripemock.support.RawStripeHttp;
import com.commerce.stripemock.support.RowLock;
import com.commerce.stripemock.support.StripeMockTestApplication;
import com.commerce.stripemock.support.StripeRows;
import com.commerce.stripemock.support.TestKeys;
import com.stripe.exception.RateLimitException;
import com.stripe.net.RequestOptions;
import com.stripe.param.PaymentIntentConfirmParams;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What an {@code error} rule does to a /v1 call (spec.md, sections 6.4 and 8.6). */
class FaultCallTest {

    private static final String INTENTS = "/v1/payment_intents";
    private static final String REFUNDS = "/v1/refunds";
    private static final String CONFIRM = "payment_intent.confirm";

    private static StripeMockTestApplication stripeMock;
    private static ControlHttp control;
    private static RawStripeHttp http;
    private static StripeRows rows;

    private final TestKeys keys;
    private final String label;

    FaultCallTest(TestInfo test) {
        this.keys = new TestKeys(test);
        this.label = keys.next();
    }

    @BeforeAll
    static void start() {
        stripeMock = StripeMockTestApplication.start();
        control = new ControlHttp(stripeMock);
        http = new RawStripeHttp(stripeMock);
        rows = new StripeRows(stripeMock);
    }

    @AfterAll
    static void stop() {
        stripeMock.close();
    }

    /** The demo of COM-154, with the client of the order service. */
    @Test
    void theRealSdkSeesARateLimitAndThenPaysWithTheSameKey() throws Exception {
        String intentId = newIntent(label);
        control.addRule(label, CONFIRM, error(429), 1);
        var params = PaymentIntentConfirmParams.builder()
                .setPaymentMethod("pm_card_visa")
                .build();
        var options = RequestOptions.builder().setIdempotencyKey(keys.next()).build();
        var intents = stripeMock.client().v1().paymentIntents();

        assertThatThrownBy(() -> intents.confirm(intentId, params, options)).isInstanceOf(RateLimitException.class);

        assertThat(intents.confirm(intentId, params, options).getStatus()).isEqualTo("succeeded");
        assertThat(rows.charges(intentId)).hasSize(1);
    }

    /** T119-04 */
    @Test
    void theOldestRuleIsUsedFirstAndEachUseLowersRemaining() {
        String path = INTENTS + "/" + newIntent(label);
        control.addRule(label, "payment_intent.retrieve", error(429), 2);
        control.addRule(label, "payment_intent.retrieve", error(403), 1);

        assertThat(http.send("GET", path, null).statusCode()).isEqualTo(429);
        assertThat(control.remaining(label)).containsExactly(1, 1);
        assertThat(http.send("GET", path, null).statusCode()).isEqualTo(429);
        assertThat(control.remaining(label)).containsExactly(0, 1);
        assertThat(http.send("GET", path, null).statusCode()).isEqualTo(403);
        assertThat(control.remaining(label)).containsExactly(0, 0);
        assertThat(http.send("GET", path, null).statusCode()).isEqualTo(200);
        assertThat(control.remaining(label)).containsExactly(0, 0);
    }

    /** T119-05. The lock makes sure that both calls want the rule before one of them gets it. */
    @Test
    void twoCallsAtTheSameMomentCannotBothUseTheLastOne() throws Exception {
        String path = INTENTS + "/" + newIntent(label);
        String ruleId = control.addRule(label, "payment_intent.retrieve", error(429), 1);

        assertThat(statusesOfTwoCallsThatWaitFor(ruleId, path)).containsExactlyInAnyOrder(429, 200);
        assertThat(control.remaining(label)).containsExactly(0);
    }

    /** schema.md 6.6: the call that loses the first rule does not get a normal reply, when a second rule matches. */
    @Test
    void theSecondOfTwoCallsAtTheSameMomentUsesTheNextRule() throws Exception {
        String path = INTENTS + "/" + newIntent(label);
        String ruleId = control.addRule(label, "payment_intent.retrieve", error(429), 1);
        control.addRule(label, "payment_intent.retrieve", error(403), 1);

        assertThat(statusesOfTwoCallsThatWaitFor(ruleId, path)).containsExactlyInAnyOrder(429, 403);
        assertThat(control.remaining(label)).containsExactly(0, 0);
    }

    /** T119-06 */
    @Test
    void aRuleTouchesOnlyItsOwnLabelAndOperation() {
        String intentId = newIntent(label);
        String otherIntentId = newIntent(keys.next());
        control.addRule(label, CONFIRM, error(429), 1);
        control.addRule(label, "payment_intent.create", error(429), 1);

        assertThat(confirm(keys.next(), otherIntentId).statusCode()).isEqualTo(200);
        assertThat(http.send("GET", INTENTS + "/" + intentId, null).statusCode())
                .isEqualTo(200);
        // No label.
        assertThat(http.send("POST", INTENTS, "amount=1000&currency=inr").statusCode())
                .isEqualTo(200);

        assertThat(control.remaining(label)).containsExactly(1, 1);
    }

    /** T119-06 */
    @Test
    void aReplayUsesNoRule() {
        String intentId = newIntent(label);
        String key = keys.next();
        HttpResponse<String> first = confirm(key, intentId);
        control.addRule(label, CONFIRM, error(500), 1);

        HttpResponse<String> replay = confirm(key, intentId);

        assertThat(replay.statusCode()).isEqualTo(200);
        assertThat(replay.body()).isEqualTo(first.body());
        assertThat(header(replay, "Idempotent-Replayed")).isEqualTo("true");
        assertThat(control.remaining(label)).containsExactly(1);
    }

    /** T119-07 */
    @Test
    void aServerErrorChangesNothingAndIsReplayedForItsKey() {
        String intentId = newIntent(label);
        String key = keys.next();
        control.addRule(label, CONFIRM, error(500), 1);

        HttpResponse<String> first = confirm(key, intentId);
        HttpResponse<String> second = confirm(key, intentId);

        assertError(first, 500, "api_error", null, null);
        assertThat(header(first, "Stripe-Should-Retry")).isEmpty();
        assertThat(second.statusCode()).isEqualTo(500);
        assertThat(second.body()).isEqualTo(first.body());
        assertThat(header(second, "Idempotent-Replayed")).isEqualTo("true");
        assertNotConfirmed(intentId);
        assertThat(confirm(keys.next(), intentId).statusCode()).isEqualTo(200);
    }

    /** T119-08. The types and the header are those of api.md 2.4 and 2.6. */
    @ParameterizedTest
    @CsvSource(textBlock = """
            429,                   , rate_limit_error     ,
            400, parameter_missing , invalid_request_error, false
            400,                   , invalid_request_error, false
            403,                   , invalid_request_error, false
            """)
    void anyOtherErrorChangesNothingAndTheSameKeyWorksAfterIt(
            int status, @Nullable String code, String type, @Nullable String shouldRetry) {
        String intentId = newIntent(label);
        String key = keys.next();
        String action = code == null
                ? error(status)
                : "{\"type\": \"error\", \"status\": %d, \"code\": \"%s\"}".formatted(status, code);
        control.addRule(label, CONFIRM, action, 1);

        HttpResponse<String> refused = confirm(key, intentId);

        assertError(refused, status, type, code, null);
        assertThat(header(refused, "Stripe-Should-Retry")).isEqualTo(shouldRetry == null ? "" : shouldRetry);
        assertNotConfirmed(intentId);

        HttpResponse<String> next = confirm(key, intentId);
        assertThat(next.statusCode()).as(next.body()).isEqualTo(200);
        assertThat(header(next, "Idempotent-Replayed")).isEmpty();
        assertThat(rows.charges(intentId)).hasSize(1);
    }

    /** T119-09 */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "payment_intent.create",
                "payment_intent.confirm",
                "payment_intent.retrieve",
                "payment_intent.cancel",
                "refund.create",
                "refund.retrieve",
                "refund.list"
            })
    void eachOperationCanBeRefused(String operation) {
        String openIntentId = newIntent(label);
        String paidIntentId = newIntent(label);
        assertThat(confirm(keys.next(), paidIntentId).statusCode()).isEqualTo(200);
        String refundForm = "payment_intent=" + paidIntentId + "&amount=100";
        String refundId = createdId(http.send("POST", REFUNDS, refundForm));
        control.addRule(label, operation, error(403), 1);

        HttpResponse<String> refused = call(operation, openIntentId, paidIntentId, refundId, refundForm);

        assertError(refused, 403, null, null);
        assertNotConfirmed(openIntentId);
        assertThat(rows.refunds(paidIntentId)).hasSize(1);
        assertThat(intentsWithTheLabel()).isEqualTo(2);
        HttpResponse<String> next = call(operation, openIntentId, paidIntentId, refundId, refundForm);
        assertThat(next.statusCode()).as(next.body()).isEqualTo(200);
    }

    /** T119-19, the part for calls. */
    @Test
    void afterTheDeleteOfAScenarioItsCallsAreNormal() {
        String intentId = newIntent(label);
        control.addRule(label, CONFIRM, error(429), 5);
        assertThat(confirm(keys.next(), intentId).statusCode()).isEqualTo(429);

        control.send("DELETE", "/_control/scenarios/" + label, null);

        assertThat(confirm(keys.next(), intentId).statusCode()).isEqualTo(200);
    }

    private int intentsWithTheLabel() {
        return stripeMock
                .jdbc()
                .sql("select count(*) from stripe_mock.payment_intent where scenario_label = ?")
                .param(label)
                .query(Integer.class)
                .single();
    }

    private static List<Integer> statusesOfTwoCallsThatWaitFor(String ruleId, String path) throws Exception {
        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<HttpResponse<String>>> calls;
            try (RowLock lock = RowLock.ofFaultRule(stripeMock, ruleId)) {
                calls = Stream.of(1, 2)
                        .map(_ -> threads.submit(() -> http.send("GET", path, null)))
                        .toList();
                lock.awaitWaitingCalls(2);
            }
            return List.of(
                    calls.getFirst().get().statusCode(), calls.getLast().get().statusCode());
        }
    }

    private HttpResponse<String> call(
            String operation, String openIntentId, String paidIntentId, String refundId, String refundForm) {
        return switch (operation) {
            case "payment_intent.create" -> http.send("POST", INTENTS, createForm(label));
            case "payment_intent.confirm" -> confirm(keys.next(), openIntentId);
            case "payment_intent.retrieve" -> http.send("GET", INTENTS + "/" + openIntentId, null);
            case "payment_intent.cancel" -> http.send("POST", INTENTS + "/" + openIntentId + "/cancel", "");
            case "refund.create" -> http.send("POST", REFUNDS, refundForm);
            case "refund.retrieve" -> http.send("GET", REFUNDS + "/" + refundId, null);
            case "refund.list" -> http.send("GET", REFUNDS + "?payment_intent=" + paidIntentId, null);
            default -> throw new IllegalArgumentException(operation);
        };
    }

    private static void assertNotConfirmed(String intentId) {
        assertThat(rows.intentStatus(intentId)).isEqualTo("requires_payment_method");
        assertThat(rows.charges(intentId)).isEmpty();
    }

    private static String error(int status) {
        return "{\"type\": \"error\", \"status\": " + status + "}";
    }

    private static String newIntent(String label) {
        return createdId(http.send("POST", INTENTS, createForm(label)));
    }

    private static String createForm(String label) {
        return "amount=1000&currency=inr&automatic_payment_methods[allow_redirects]=never&metadata[order_id]=" + label;
    }

    private static String createdId(HttpResponse<String> reply) {
        assertThat(reply.statusCode()).as(reply.body()).isEqualTo(200);
        return json(reply.body()).path("id").asString("");
    }

    private static HttpResponse<String> confirm(String key, String intentId) {
        return http.sendWithKey(key, "POST", INTENTS + "/" + intentId + "/confirm", "payment_method=pm_card_visa");
    }
}
