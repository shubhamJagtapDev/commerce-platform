package com.commerce.stripemock.paymentintent;

import static com.commerce.stripemock.support.RawStripeHttp.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import com.commerce.stripemock.support.RawStripeHttp;
import com.commerce.stripemock.support.StripeMockTestApplication;
import com.stripe.exception.InvalidRequestException;
import com.stripe.exception.StripeException;
import com.stripe.model.PaymentIntent;
import com.stripe.param.PaymentIntentCreateParams;
import java.net.http.HttpResponse;
import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.JsonNode;

class CreateAndReadPaymentIntentTest {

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

    /** T116-01 */
    @Test
    void createGivesAnOpenIntentWithEveryFieldInOrder() throws StripeException {
        long before = Instant.now().getEpochSecond();

        PaymentIntent intent = create(PaymentIntentCreateParams.builder()
                .setAmount(129_900L)
                .setCurrency("inr")
                .putMetadata("order_id", "O-42")
                .build());

        JsonNode body = json(intent.getLastResponse().body());
        assertThat(intent.getLastResponse().code()).isEqualTo(200);
        assertThat(body.propertyNames())
                .containsExactly(
                        "id",
                        "object",
                        "amount",
                        "amount_received",
                        "currency",
                        "status",
                        "capture_method",
                        "created",
                        "livemode",
                        "metadata",
                        "latest_charge",
                        "last_payment_error",
                        "next_action",
                        "canceled_at",
                        "cancellation_reason");
        assertThat(intent.getId()).matches("pi_[0-9A-Za-z]{24}");
        assertThat(intent.getObject()).isEqualTo("payment_intent");
        assertThat(intent.getAmount()).isEqualTo(129_900L);
        assertThat(intent.getAmountReceived()).isZero();
        assertThat(intent.getCurrency()).isEqualTo("inr");
        assertThat(intent.getStatus()).isEqualTo("requires_payment_method");
        assertThat(intent.getCaptureMethod()).isEqualTo("automatic_async");
        assertThat(intent.getCreated()).isBetween(before - 5, Instant.now().getEpochSecond() + 5);
        assertThat(intent.getLivemode()).isFalse();
        assertThat(intent.getMetadata()).containsExactly(java.util.Map.entry("order_id", "O-42"));
        for (String empty :
                new String[] {"latest_charge", "last_payment_error", "next_action", "canceled_at", "cancellation_reason"
                }) {
            assertThat(body.path(empty).isNull()).as(empty).isTrue();
        }
    }

    /** T116-01: the values that mean the normal behaviour are accepted (api.md 2.2 and 3.1). */
    @Test
    void createAcceptsTheParametersOfTheOrderService() {
        HttpResponse<String> reply = http.send(
                "POST",
                "/v1/payment_intents",
                "amount=50&currency=inr&confirm=false&capture_method=automatic"
                        + "&automatic_payment_methods[enabled]=true"
                        + "&automatic_payment_methods[allow_redirects]=never");

        assertThat(reply.statusCode()).as(reply.body()).isEqualTo(200);
        assertThat(json(reply.body()).path("capture_method").asString("")).isEqualTo("automatic");
    }

    /** T116-02 */
    @Test
    void retrieveGivesTheSameObject() throws StripeException {
        PaymentIntent created = create(PaymentIntentCreateParams.builder()
                .setAmount(129_900L)
                .setCurrency("inr")
                .putMetadata("order_id", "O-42")
                .build());

        PaymentIntent read = stripeMock.client().v1().paymentIntents().retrieve(created.getId());

        assertThat(json(read.getLastResponse().body()))
                .isEqualTo(json(created.getLastResponse().body()));
    }

    /** T116-02 */
    @Test
    void retrieveOfAnUnknownIdGivesResourceMissing() {
        assertThatExceptionOfType(InvalidRequestException.class)
                .isThrownBy(() -> stripeMock.client().v1().paymentIntents().retrieve("pi_missing"))
                .satisfies(error -> {
                    assertThat(error.getStatusCode()).isEqualTo(404);
                    assertThat(error.getCode()).isEqualTo("resource_missing");
                    assertThat(error.getParam()).isEqualTo("intent");
                    assertThat(error.getStripeError().getMessage()).isEqualTo("No such payment_intent: 'pi_missing'");
                });
    }

    /** T116-08 */
    @Test
    void anAmountThatIsSentTwiceUsesTheLastValue() {
        HttpResponse<String> reply = http.send("POST", "/v1/payment_intents", "amount=1000&amount=2000&currency=inr");

        assertThat(reply.statusCode()).as(reply.body()).isEqualTo(200);
        assertThat(json(reply.body()).path("amount").asLong()).isEqualTo(2000);
    }

    /** T116-08 */
    @Test
    void textOutsideAsciiInMetadataComesBackUnchanged() throws StripeException {
        PaymentIntent created = create(PaymentIntentCreateParams.builder()
                .setAmount(129_900L)
                .setCurrency("inr")
                .putMetadata("note", "₹1,299 — café")
                .build());

        PaymentIntent read = stripeMock.client().v1().paymentIntents().retrieve(created.getId());

        assertThat(created.getMetadata()).containsEntry("note", "₹1,299 — café");
        assertThat(read.getMetadata()).containsEntry("note", "₹1,299 — café");
    }

    /** T116-10 */
    @ParameterizedTest(name = "scenario={0}, order_id={1}: label {2}")
    @CsvSource(
            nullValues = "none",
            value = {"F06:run-7, O-42, F06:run-7", "F06:run-7, none, F06:run-7", "none, O-42, O-42", "none, none, none"
            })
    void theLabelComesFromTheMetadata(@Nullable String scenario, @Nullable String orderId, @Nullable String label)
            throws StripeException {
        PaymentIntentCreateParams.Builder params =
                PaymentIntentCreateParams.builder().setAmount(129_900L).setCurrency("inr");
        if (scenario != null) {
            params.putMetadata("scenario", scenario);
        }
        if (orderId != null) {
            params.putMetadata("order_id", orderId);
        }

        PaymentIntent created = create(params.build());

        String stored = stripeMock
                .jdbc()
                .sql("select coalesce(scenario_label, 'none') from stripe_mock.payment_intent where id = ?")
                .param(created.getId())
                .query(String.class)
                .single();
        assertThat(stored).isEqualTo(label == null ? "none" : label);
    }

    private static PaymentIntent create(PaymentIntentCreateParams params) throws StripeException {
        return stripeMock.client().v1().paymentIntents().create(params);
    }
}
