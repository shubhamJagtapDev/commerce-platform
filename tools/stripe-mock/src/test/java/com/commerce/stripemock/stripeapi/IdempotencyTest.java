package com.commerce.stripemock.stripeapi;

import static com.commerce.stripemock.support.RawStripeHttp.assertError;
import static com.commerce.stripemock.support.RawStripeHttp.header;
import static com.commerce.stripemock.support.RawStripeHttp.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import com.commerce.stripemock.support.IdempotencyRows;
import com.commerce.stripemock.support.RawStripeHttp;
import com.commerce.stripemock.support.StripeMockTestApplication;
import com.commerce.stripemock.support.TestKeys;
import com.stripe.exception.IdempotencyException;
import com.stripe.exception.StripeException;
import com.stripe.model.PaymentIntent;
import com.stripe.net.RequestOptions;
import com.stripe.param.PaymentIntentCreateParams;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

/** One key runs its work once (spec.md 6.2). */
class IdempotencyTest {

    private static final String PATH = "/v1/payment_intents";

    private static StripeMockTestApplication stripeMock;
    private static RawStripeHttp http;
    private static IdempotencyRows rows;

    private final TestKeys keys;

    IdempotencyTest(TestInfo test) {
        this.keys = new TestKeys(test);
    }

    @BeforeAll
    static void start() {
        stripeMock = StripeMockTestApplication.start();
        http = new RawStripeHttp(stripeMock);
        rows = new IdempotencyRows(stripeMock);
    }

    @AfterAll
    static void stop() {
        stripeMock.close();
    }

    /** T116-12 */
    @Test
    void theSameKeyAndBodyGiveTheFirstReplyAgain() {
        String key = keys.next();
        String form = form(1000, key) + "&metadata[note]=%E2%82%B91%2C299";

        HttpResponse<String> first = http.sendWithKey(key, "POST", PATH, form);
        HttpResponse<String> second = http.sendWithKey(key, "POST", PATH, form);
        HttpResponse<String> third = http.sendWithKey(key, "POST", PATH, form);

        assertThat(first.statusCode()).as(first.body()).isEqualTo(200);
        assertNotReplayed(first);
        assertReplayOf(first, second);
        assertReplayOf(first, third);
        assertThat(header(third, "Request-Id")).isNotEqualTo(header(second, "Request-Id"));
        assertThat(intentsOf(key)).isEqualTo(1);
    }

    /** T116-12: api.md 2.5 sorts the parameters, so their order on the wire does not count. */
    @Test
    void theSameParametersInAnotherOrderAreTheSameBody() {
        String key = keys.next();

        HttpResponse<String> first =
                http.sendWithKey(key, "POST", PATH, "amount=1000&currency=inr&metadata[order_id]=" + key);
        HttpResponse<String> second =
                http.sendWithKey(key, "POST", PATH, "metadata%5Border_id%5D=" + key + "&currency=inr&amount=1000");

        assertReplayOf(first, second);
    }

    /** T116-12, with the client of the order service. */
    @Test
    void theSdkGetsTheSameIntentForTheSameKey() throws StripeException {
        String key = keys.next();

        PaymentIntent first = createWithSdk(1000, key);
        PaymentIntent second = createWithSdk(1000, key);

        assertThat(second.getId()).isEqualTo(first.getId());
        assertThat(second.getLastResponse().headers().firstValue("Idempotent-Replayed"))
                .contains("true");
    }

    /** T116-13. The claim holds the hash of api.md 2.5, so another hash form gives {@code 400} here. */
    @Test
    void aKeyThatIsInUseGives409() {
        String key = keys.next();
        rows.insertClaim(key, """
                POST
                /v1/payment_intents
                amount=2000
                currency=inr
                metadata[note]=₹ a=b
                metadata[order_id]=%s
                """.formatted(key));

        HttpResponse<String> reply = http.sendWithKey(
                key,
                "POST",
                PATH,
                "metadata[order_id]=" + key + "&amount=1000&amount=2000&currency=inr&metadata[note]=%E2%82%B9+a%3Db");

        assertError(reply, 409, "idempotency_error", "idempotency_key_in_use", null);
        assertThat(header(reply, "Stripe-Should-Retry")).isEqualTo("true");
        assertNotReplayed(reply);
        assertThat(intentsOf(key)).isZero();
    }

    /** T116-14 */
    @Test
    void eightEqualCreatesAtOnceMakeOneIntent() throws Exception {
        String key = keys.next();
        String form = form(1000, key);
        int calls = 8;
        CyclicBarrier together = new CyclicBarrier(calls);

        List<HttpResponse<String>> replies = new ArrayList<>();
        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<HttpResponse<String>>> running = new ArrayList<>();
            for (int call = 0; call < calls; call++) {
                running.add(threads.submit(() -> {
                    together.await();
                    return http.sendWithKey(key, "POST", PATH, form);
                }));
            }
            for (Future<HttpResponse<String>> reply : running) {
                replies.add(reply.get());
            }
        }

        // Also eight times 200 is correct: a call that arrives after the save gets the replay.
        assertThat(replies).extracting(HttpResponse::statusCode).contains(200).isSubsetOf(200, 409);
        assertThat(replies.stream()
                        .filter(reply -> reply.statusCode() == 200)
                        .map(HttpResponse::body)
                        .distinct())
                .hasSize(1);
        assertThat(intentsOf(key)).isEqualTo(1);
    }

    /** T116-15 */
    @Test
    void theSameKeyWithAnotherBodyGives400AndKeepsTheFirstReply() {
        String key = keys.next();
        HttpResponse<String> first = http.sendWithKey(key, "POST", PATH, form(1000, key));

        HttpResponse<String> other = http.sendWithKey(key, "POST", PATH, form(2000, key));

        assertError(other, 400, "idempotency_error", null, null);
        assertThat(header(other, "Stripe-Should-Retry")).isEqualTo("false");
        assertNotReplayed(other);
        assertReplayOf(first, http.sendWithKey(key, "POST", PATH, form(1000, key)));
        assertThat(intentsOf(key)).isEqualTo(1);
    }

    /** T116-15: flows.md 5 says "any, other hash", so also while the first call runs. */
    @Test
    void anotherBodyGives400AlsoWhileTheKeyIsInUse() {
        String key = keys.next();
        rows.insertClaim(key, "the text of another call");

        HttpResponse<String> reply = http.sendWithKey(key, "POST", PATH, form(1000, key));

        assertError(reply, 400, "idempotency_error", null, null);
    }

    /** T116-15: the order service sees the exception class. */
    @Test
    void theSdkThrowsItsIdempotencyExceptionForAnotherBody() throws StripeException {
        String key = keys.next();
        createWithSdk(1000, key);

        assertThatExceptionOfType(IdempotencyException.class)
                .isThrownBy(() -> createWithSdk(2000, key))
                .satisfies(error -> assertThat(error.getStatusCode()).isEqualTo(400));
    }

    /** T116-16 */
    @Test
    void aParameterErrorDoesNotUseUpTheKey() {
        String key = keys.next();

        HttpResponse<String> bad = http.sendWithKey(key, "POST", PATH, "currency=inr");
        HttpResponse<String> good = http.sendWithKey(key, "POST", PATH, form(1000, key));

        assertError(bad, 400, "parameter_missing", "amount");
        assertThat(good.statusCode()).as(good.body()).isEqualTo(200);
        assertNotReplayed(good);
    }

    /** T116-18 */
    @Test
    void aKeyOf255CharactersWorks() {
        String key = longKey(255);

        HttpResponse<String> first = http.sendWithKey(key, "POST", PATH, form(1000, keys.next()));

        assertThat(first.statusCode()).as(first.body()).isEqualTo(200);
        assertThat(rows.count(key)).isEqualTo(1);
    }

    /** T116-18. The message was seen on Stripe (api.md 2.6). */
    @Test
    void aKeyOf256CharactersIsRefused() {
        String label = keys.next();

        HttpResponse<String> reply = http.sendWithKey(longKey(256), "POST", PATH, form(1000, label));

        assertThat(assertError(reply, 400, "idempotency_error", null, null)
                        .path("message")
                        .asString(""))
                .isEqualTo("Idempotent key length is 256 characters long, which is outside accepted lengths. "
                        + "Idempotent Keys must be 1-255 characters long.");
        assertThat(intentsOf(label)).isZero();
    }

    /** lld.md 3.1: the key length is checked after the parameters. */
    @Test
    void aBadParameterIsReportedBeforeAKeyThatIsTooLong() {
        HttpResponse<String> reply = http.sendWithKey(longKey(256), "POST", PATH, "currency=inr");

        assertError(reply, 400, "parameter_missing", "amount");
    }

    /** T116-18 */
    @Test
    void aKeyOnAGetHasNoEffect() {
        String key = keys.next();
        HttpResponse<String> created = http.sendWithKey(key, "POST", PATH, form(1000, key));
        String intent = PATH + "/" + json(created.body()).path("id").asString("");

        HttpResponse<String> sameKey = http.sendWithKey(key, "GET", intent, null);
        HttpResponse<String> longKey = http.sendWithKey(longKey(256), "GET", intent, null);
        String unusedKey = keys.next();
        HttpResponse<String> newKey = http.sendWithKey(unusedKey, "GET", intent, null);

        for (HttpResponse<String> reply : List.of(sameKey, longKey, newKey)) {
            assertThat(reply.statusCode()).as(reply.body()).isEqualTo(200);
            assertNotReplayed(reply);
        }
        assertThat(rows.count(unusedKey)).isZero();
    }

    /** T116-18. An empty header counts as no key (lld.md 17, point 3). */
    @Test
    void aPostWithoutAKeyRunsEachTime() {
        String label = keys.next();

        HttpResponse<String> first = http.send("POST", PATH, form(1000, label));
        HttpResponse<String> second = http.send("POST", PATH, form(1000, label));
        HttpResponse<String> emptyKey = http.sendWithKey("", "POST", PATH, form(1000, label));

        for (HttpResponse<String> reply : List.of(first, second, emptyKey)) {
            assertThat(reply.statusCode()).as(reply.body()).isEqualTo(200);
            assertNotReplayed(reply);
        }
        assertThat(intentsOf(label)).isEqualTo(3);
    }

    /**
     * lld.md 3.4: an unexpected error releases the key. PostgreSQL refuses the character 0 in {@code jsonb}, so the
     * work fails after the claim. T116-21 (slice 116-3) proves the same rule with a lock.
     */
    @Test
    void anUnexpectedErrorReleasesTheKey() {
        String key = keys.next();
        String form = form(1000, key) + "&metadata[note]=%00";

        HttpResponse<String> first = http.sendWithKey(key, "POST", PATH, form);
        HttpResponse<String> second = http.sendWithKey(key, "POST", PATH, form);

        assertError(first, 500, "api_error", null, null);
        assertError(second, 500, "api_error", null, null);
        assertNotReplayed(second);
        assertThat(rows.count(key)).isZero();
        assertThat(intentsOf(key)).isZero();
    }

    private static void assertReplayOf(HttpResponse<String> first, HttpResponse<String> reply) {
        assertThat(reply.statusCode()).as(reply.body()).isEqualTo(first.statusCode());
        assertThat(reply.body()).isEqualTo(first.body());
        assertThat(header(reply, "Idempotent-Replayed")).isEqualTo("true");
        assertThat(header(reply, "Original-Request")).isEqualTo(header(first, "Request-Id"));
        assertThat(header(reply, "Request-Id"))
                .matches("req_[0-9A-Za-z]{14}")
                .isNotEqualTo(header(first, "Request-Id"));
        assertThat(header(reply, "Content-Type")).isEqualTo("application/json");
        assertThat(header(reply, "Stripe-Should-Retry")).isEqualTo(header(first, "Stripe-Should-Retry"));
    }

    private static void assertNotReplayed(HttpResponse<String> reply) {
        assertThat(header(reply, "Idempotent-Replayed")).isEmpty();
        assertThat(header(reply, "Original-Request")).isEmpty();
    }

    private static PaymentIntent createWithSdk(long amount, String key) throws StripeException {
        PaymentIntentCreateParams params = PaymentIntentCreateParams.builder()
                .setAmount(amount)
                .setCurrency("inr")
                .putMetadata("order_id", key)
                .build();
        return stripeMock
                .client()
                .v1()
                .paymentIntents()
                .create(params, RequestOptions.builder().setIdempotencyKey(key).build());
    }

    private static int intentsOf(String label) {
        return stripeMock
                .jdbc()
                .sql("select count(*) from stripe_mock.payment_intent where scenario_label = ?")
                .param(label)
                .query(Integer.class)
                .single();
    }

    private static String form(long amount, String label) {
        return "amount=" + amount + "&currency=inr&metadata[order_id]=" + label;
    }

    private String longKey(int length) {
        String key = keys.next();
        return key + "k".repeat(length - key.length());
    }
}
