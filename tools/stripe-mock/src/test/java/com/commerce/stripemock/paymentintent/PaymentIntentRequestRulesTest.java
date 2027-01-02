package com.commerce.stripemock.paymentintent;

import static com.commerce.stripemock.support.RawStripeHttp.assertError;
import static com.commerce.stripemock.support.RawStripeHttp.header;
import static com.commerce.stripemock.support.RawStripeHttp.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.commerce.stripemock.support.RawStripeHttp;
import com.commerce.stripemock.support.StripeMockTestApplication;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.JsonNode;

@ExtendWith(OutputCaptureExtension.class)
class PaymentIntentRequestRulesTest {

    private static final String PATH = "/v1/payment_intents";
    private static final String GOOD = "amount=129900&currency=inr";

    private static StripeMockTestApplication stripeMock;
    private static RawStripeHttp http;

    @BeforeAll
    static void start() {
        stripeMock = StripeMockTestApplication.start();
        http = new RawStripeHttp(stripeMock);
    }

    @AfterAll
    static void stop() {
        stripeMock.close();
    }

    /** T116-03. On an unknown path, the {@code 401} comes before the {@code 404}. */
    @ParameterizedTest
    @CsvSource(
            nullValues = "none",
            value = {
                "none, /v1/payment_intents",
                "none, /v1/nothing",
                "Bearer sk_test_wrong_key_1234, /v1/payment_intents",
                "Bearer sk_test_wrong_key_1234, /v1/nothing",
                "Basic c2tfdGVzdF9zdHJpcGVfbW9jazo=, /v1/payment_intents",
                "Basic c2tfdGVzdF9zdHJpcGVfbW9jazo=, /v1/nothing"
            })
    void aCallWithoutTheKeyGives401(@Nullable String authorization, String path) {
        HttpResponse<String> reply = http.sendAs(authorization, "POST", path, GOOD);

        assertError(reply, 401, null, null);
        assertThat(reply.body()).doesNotContain("sk_test_wrong_key_1234");
    }

    /** T116-04 */
    @ParameterizedTest
    @CsvSource({
        "GET, /v1/nothing",
        "POST, /v1/nothing",
        "GET, /v1/payment_intents",
        "DELETE, /v1/payment_intents/pi_missing",
        "POST, /v1/payment_intents/pi_missing",
        "OPTIONS, /v1/payment_intents",
        "OPTIONS, /v1/nothing"
    })
    void anUnknownPathOrAWrongMethodGives404(String method, String path) {
        assertError(http.send(method, path, null), 404, null, null);
    }

    /** T116-05 */
    @ParameterizedTest(name = "{0}: {1} {2}")
    @CsvSource(
            nullValues = "none",
            value = {
                "currency=inr, parameter_missing, amount",
                "amount=1000, parameter_missing, currency",
                "amount=49&currency=inr, amount_too_small, amount",
                "amount=abc&currency=inr, parameter_invalid_integer, amount",
                "amount=12.50&currency=inr, parameter_invalid_integer, amount",
                "amount=-100&currency=inr, parameter_invalid_integer, amount",
                "amount=99999999999999999999&currency=inr, parameter_invalid_integer, amount",
                "amount=1000&currency=INR, none, currency",
                "amount=1000&currency=rupees, none, currency",
                "amount=1000&currency=inr&confirm=yes, none, confirm",
                "amount=1000&currency=inr&capture_method=later, none, capture_method",
                "amount=1000&currency=inr&automatic_payment_methods[allow_redirects]=sometimes,"
                        + " none, automatic_payment_methods[allow_redirects]"
            })
    void aBadParameterGives400(String form, @Nullable String code, String param) {
        assertError(http.send("POST", PATH, form), 400, code, param);
    }

    /** T116-05 */
    @ParameterizedTest(name = "{0}")
    @MethodSource("metadataOverALimit")
    void metadataOverALimitGives400(String limit, String metadata) {
        assertError(http.send("POST", PATH, GOOD + "&" + metadata), 400, null, "metadata");
    }

    private static Stream<Arguments> metadataOverALimit() {
        return Stream.of(
                Arguments.of("51 keys", keys(51)),
                Arguments.of("a key of 41 characters", "metadata[" + "k".repeat(41) + "]=v"),
                Arguments.of("a value of 501 characters", "metadata[k]=" + "v".repeat(501)));
    }

    /** T116-05: the limits themselves are allowed, and an empty value is left out (api.md 2.2). */
    @Test
    void metadataAtItsLimitsIsAccepted() {
        String form = GOOD + "&" + keys(48) + "&metadata[" + "k".repeat(40) + "]=v&metadata[long]=" + "v".repeat(500)
                + "&metadata[empty]=";

        HttpResponse<String> reply = http.send("POST", PATH, form);

        assertThat(reply.statusCode()).as(reply.body()).isEqualTo(200);
        JsonNode metadata = json(reply.body()).path("metadata");
        assertThat(metadata.size()).isEqualTo(50);
        assertThat(metadata.has("empty")).isFalse();
    }

    /** T116-06. The unknown name is reported, also when a parameter is missing or bad. */
    @ParameterizedTest
    @ValueSource(strings = {GOOD + "&metadata_order=O-42", "metadata_order=O-42", "amount=abc&metadata_order=O-42"})
    void anUnknownParameterIsReportedFirst(String form) {
        assertError(http.send("POST", PATH, form), 400, "parameter_unknown", "metadata_order");
    }

    /** T116-06: retrieve accepts no parameter, also no metadata (api.md, A1). */
    @Test
    void retrieveRefusesMetadata() {
        assertError(
                http.send("GET", PATH + "/pi_missing?metadata[a]=b", null), 400, "parameter_unknown", "metadata[a]");
    }

    /** api.md 2.3: unknown, not supported, missing, bad value, amount minimum. */
    @ParameterizedTest
    @CsvSource(
            nullValues = "none",
            value = {
                "payment_method=x&zzz=1, parameter_unknown, zzz",
                "currency=inr&confirm=true, none, confirm",
                "currency=inr&confirm=yes, parameter_missing, amount",
                "amount=abc, parameter_missing, currency",
                "amount=1&currency=INR, none, currency"
            })
    void theFirstCheckThatFailsIsReported(String form, @Nullable String code, String param) {
        assertError(http.send("POST", PATH, form), 400, code, param);
    }

    /**
     * T116-05 to T116-07 for confirm (api.md 2.2 and 3.2). The intent does not exist, so the {@code 400} also proves
     * that the parameters are checked before the intent is read.
     */
    @ParameterizedTest(name = "{0}: {1} {2}")
    @CsvSource(
            nullValues = "none",
            value = {
                "return_url=https://shop.example/return, parameter_missing, payment_method",
                "payment_method=pm_card_visa&zzz=1, parameter_unknown, zzz",
                "zzz=1, parameter_unknown, zzz",
                "payment_method=pm_card_visa&metadata[a]=b, parameter_unknown, metadata[a]",
                "confirmation_token=ctoken_1&zzz=1, parameter_unknown, zzz",
                "confirmation_token=ctoken_1, none, confirmation_token",
                "payment_method=pm_card_visa&error_on_requires_action=true, none, error_on_requires_action"
            })
    void aBadParameterOfConfirmGives400(String form, @Nullable String code, String param) {
        assertError(http.send("POST", PATH + "/pi_missing/confirm", form), 400, code, param);
    }

    /** T116-05 and T116-06 for cancel (api.md 3.4). It has no parameter for T116-07. The intent does not exist. */
    @ParameterizedTest(name = "{0}: {1} {2}")
    @CsvSource(
            nullValues = "none",
            value = {
                "cancellation_reason=bored, none, cancellation_reason",
                "zzz=1, parameter_unknown, zzz",
                "cancellation_reason=bored&zzz=1, parameter_unknown, zzz",
                "metadata[a]=b, parameter_unknown, metadata[a]"
            })
    void aBadParameterOfCancelGives400(String form, @Nullable String code, String param) {
        assertError(http.send("POST", PATH + "/pi_missing/cancel", form), 400, code, param);
    }

    /** The messages of api.md, sections 2.1 and 2.6. */
    @ParameterizedTest
    @CsvSource(
            nullValues = "none",
            delimiter = '|',
            value = {
                "none | amount=1000&currency=inr | You did not provide an API key.",
                "Bearer sk_test_wrong_key_1234 | amount=1000&currency=inr | Invalid API Key provided: sk_test_****1234",
                "valid | amount=49&currency=inr | Amount must be at least 50 minor units.",
                "valid | amount=1000&currency=INR | Invalid currency: INR."
            })
    void theReplyHasItsMessage(@Nullable String authorization, String form, String message) {
        String header =
                "valid".equals(authorization) ? "Bearer " + stripeMock.property("stripe-mock.api-key") : authorization;

        HttpResponse<String> reply = http.sendAs(header, "POST", PATH, form);

        assertThat(json(reply.body()).path("error").path("message").asString(""))
                .isEqualTo(message);
    }

    /** lld.md 13: one line for each call, with its request ID, and never the API key. */
    @Test
    void eachCallWritesOneLogLine(CapturedOutput output) {
        HttpResponse<String> reply = http.send("GET", PATH + "/pi_logged", null);

        String requestId = header(reply, "Request-Id");
        // The reply can arrive before the filter has written its line.
        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(output.getAll().lines().filter(line -> line.contains(requestId)))
                        .singleElement()
                        .asString()
                        .contains("requestId=" + requestId)
                        .contains("GET " + PATH + "/pi_logged")
                        .contains("404")
                        .doesNotContain(stripeMock.property("stripe-mock.api-key")));
    }

    /** T116-07 for confirm. */
    @ParameterizedTest
    @ValueSource(strings = {"confirmation_token=ctoken_1", "error_on_requires_action=true"})
    void anUnsupportedFeatureOfConfirmIsRefusedByName(String parameter) {
        HttpResponse<String> reply =
                http.send("POST", PATH + "/pi_missing/confirm", "payment_method=pm_card_visa&" + parameter);

        assertThat(json(reply.body()).path("error").path("message").asString(""))
                .startsWith("stripe-mock does not support " + parameter)
                .contains("api.md");
    }

    /** T116-07 for create. */
    @ParameterizedTest
    @CsvSource({
        "confirm=true, confirm, confirm=true",
        "payment_method=pm_card_visa, payment_method, payment_method=pm_card_visa",
        "capture_method=manual, capture_method, capture_method=manual",
        "automatic_payment_methods[enabled]=false, automatic_payment_methods[enabled],"
                + " automatic_payment_methods[enabled]=false",
        "payment_method_types[0]=card, payment_method_types, payment_method_types"
    })
    void anUnsupportedFeatureIsRefusedByName(String parameter, String param, String named) {
        HttpResponse<String> reply = http.send("POST", PATH, GOOD + "&" + parameter);

        assertThat(reply.statusCode()).as(reply.body()).isEqualTo(400);
        JsonNode error = json(reply.body()).path("error");
        assertThat(error.path("type").asString("")).isEqualTo("invalid_request_error");
        assertThat(error.has("code")).isFalse();
        // The A2 table does not say whether the name of a list keeps its index.
        assertThat(error.path("param").asString("")).startsWith(param);
        assertThat(error.path("message").asString(""))
                .startsWith("stripe-mock does not support " + named)
                .contains("api.md");
    }

    /** T116-08 */
    @Test
    void aBrokenPercentCodeGives400() {
        assertError(http.send("POST", PATH, GOOD + "&metadata[note]=%zz"), 400, null, null);
    }

    /** T116-09 */
    @Test
    void everyReplyHasTheStripeHeaders() {
        List<HttpResponse<String>> replies = new ArrayList<>();
        replies.add(http.send("POST", PATH, GOOD));
        replies.add(http.send("POST", PATH, "currency=inr"));
        replies.add(http.send("POST", PATH, GOOD + "&metadata[note]=%zz"));
        replies.add(http.sendAs(null, "POST", PATH, GOOD));
        replies.add(http.send("GET", PATH + "/pi_missing", null));
        replies.add(http.send("GET", "/v1/nothing", null));
        replies.add(http.send("DELETE", PATH + "/pi_missing", null));

        assertThat(replies).extracting(HttpResponse::statusCode).containsExactly(200, 400, 400, 401, 404, 404, 404);
        for (HttpResponse<String> reply : replies) {
            assertThat(header(reply, "Content-Type")).as(reply.body()).isEqualTo("application/json");
            assertThat(header(reply, "Request-Id")).as(reply.body()).matches("req_[0-9A-Za-z]{14}");
            assertThat(header(reply, "Stripe-Version")).as(reply.body()).isEqualTo("2025-12-15.clover");
            assertThat(header(reply, "Stripe-Should-Retry"))
                    .as(reply.body())
                    .isEqualTo(reply.statusCode() == 200 ? "" : "false");
            assertThat(header(reply, "Idempotent-Replayed")).isEmpty();
            assertThat(header(reply, "Original-Request")).isEmpty();
        }
        assertThat(replies.stream().map(reply -> header(reply, "Request-Id")).collect(Collectors.toSet()))
                .hasSize(replies.size());
    }

    private static String keys(int count) {
        return IntStream.range(0, count)
                .mapToObj(index -> "metadata[k" + index + "]=v")
                .collect(Collectors.joining("&"));
    }
}
