package com.commerce.stripemock.refund;

import static com.commerce.stripemock.refund.RefundRequests.ok;
import static com.commerce.stripemock.support.RawStripeHttp.assertError;
import static com.commerce.stripemock.support.RawStripeHttp.json;
import static org.assertj.core.api.Assertions.assertThat;

import com.commerce.stripemock.support.RawStripeHttp;
import com.commerce.stripemock.support.StripeMockTestApplication;
import com.commerce.stripemock.support.StripeRows;
import com.commerce.stripemock.support.TestKeys;
import com.stripe.exception.StripeException;
import com.stripe.model.Refund;
import com.stripe.model.StripeCollection;
import com.stripe.param.RefundListParams;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;

/** Read one refund, and list the refunds of an intent (spec.md 8.4). */
class ReadRefundsTest {

    private static StripeMockTestApplication stripeMock;
    private static RawStripeHttp http;
    private static StripeRows rows;

    private final RefundRequests requests;
    private final String label;

    ReadRefundsTest(TestInfo test) {
        TestKeys keys = new TestKeys(test);
        this.requests = new RefundRequests(http, keys);
        this.label = keys.next();
    }

    @BeforeAll
    static void start() {
        stripeMock = StripeMockTestApplication.start();
        http = new RawStripeHttp(stripeMock);
        rows = new StripeRows(stripeMock);
    }

    @AfterAll
    static void stop() {
        stripeMock.close();
    }

    /** T116-43 */
    @Test
    void retrieveGivesTheObjectOfTheCreate() {
        String intentId = requests.paidIntent(label, 1000);
        JsonNode created = requests.refunded(intentId, "&amount=600&metadata[note]=late");

        assertThat(json(ok(requests.read(created.path("id").asString(""))).body()))
                .isEqualTo(created);
    }

    /** api.md 2.7: a later read shows the current row, also the fields of a failure. */
    @Test
    void retrieveShowsAFailedRefund() {
        String intentId = requests.paidIntent(label, 1000);
        String refundId = requests.refunded(intentId, "").path("id").asString("");
        rows.failRefund(refundId);

        JsonNode refund = json(ok(requests.read(refundId)).body());

        assertThat(refund.path("status").asString("")).isEqualTo("failed");
        assertThat(refund.path("failure_reason").asString("")).isEqualTo("expired_or_canceled_card");
        assertThat(refund.path("failure_balance_transaction").asString("")).isEqualTo("txn_000000000000000000000001");
    }

    /** api.md 3.6 */
    @Test
    void retrieveOfAnUnknownRefundGives404() {
        JsonNode error = assertError(requests.read("re_missing"), 404, "resource_missing", "id");

        assertThat(error.path("message").asString("")).isEqualTo("No such refund: 're_missing'");
    }

    /** T116-43: with three refunds, a limit of 3 is full, but nothing more exists. */
    @ParameterizedTest(name = "limit {0}")
    @CsvSource(
            nullValues = "none",
            value = {"1, 1, true", "2, 2, true", "3, 3, false", "4, 3, false", "100, 3, false", "none, 3, false"})
    void theListIsNewestFirstWithACorrectHasMore(@Nullable Integer limit, int size, boolean hasMore) {
        String intentId = requests.paidIntent(label, 1000);
        List<JsonNode> newestFirst = new ArrayList<>();
        for (int amount : new int[] {100, 200, 300}) {
            newestFirst.addFirst(requests.refunded(intentId, "&amount=" + amount));
        }

        JsonNode list = json(ok(requests.list(intentId, limit == null ? "" : "&limit=" + limit))
                .body());

        assertThat(list.propertyNames()).containsExactly("object", "data", "has_more", "url");
        assertThat(list.path("object").asString("")).isEqualTo("list");
        assertThat(list.path("url").asString("")).isEqualTo("/v1/refunds");
        assertThat(list.path("data").values()).containsExactlyElementsOf(newestFirst.subList(0, size));
        assertThat(list.path("has_more").asBoolean()).isEqualTo(hasMore);
    }

    /** T116-43: the default limit is 10. */
    @Test
    void withNoLimitTheListHoldsTen() {
        String intentId = requests.paidIntent(label, 1000);
        for (int i = 0; i < 11; i++) {
            requests.refunded(intentId, "&amount=1");
        }

        JsonNode list = json(ok(requests.list(intentId, "")).body());

        assertThat(list.path("data").size()).isEqualTo(10);
        assertThat(list.path("has_more").asBoolean()).isTrue();
    }

    /** api.md 3.7: at the same time, the higher ID comes first. */
    @Test
    void refundsOfTheSameTimeAreOrderedByTheirId() {
        String intentId = requests.paidIntent(label, 1000);
        for (int i = 0; i < 5; i++) {
            requests.refunded(intentId, "&amount=100");
        }
        List<String> highestIdFirst = rows.giveRefundsTheSameTime(intentId);

        JsonNode list = json(ok(requests.list(intentId, "")).body());

        assertThat(list.path("data").values())
                .extracting(refund -> refund.path("id").asString(""))
                .containsExactlyElementsOf(highestIdFirst);
    }

    /** An intent with no refund has an empty list, also when it was never paid. Other refunds do not show. */
    @ParameterizedTest(name = "{0}")
    @CsvSource({"new", "declined", "paid"})
    void anIntentWithNoRefundHasAnEmptyList(String state) {
        requests.refunded(requests.paidIntent(label, 1000), "");
        String intentId = requests.newIntent(label, 1000);
        switch (state) {
            case "declined" -> requests.confirm(intentId, "pm_card_chargeDeclined");
            case "paid" -> ok(requests.confirm(intentId, "pm_card_visa"));
            default -> {}
        }

        assertThat(json(ok(requests.list(intentId, "")).body()))
                .isEqualTo(json("{\"object\":\"list\",\"data\":[],\"has_more\":false,\"url\":\"/v1/refunds\"}"));
    }

    /** T116-41 */
    @Test
    void aListOfAnUnknownIntentGives404() {
        assertError(requests.list("pi_missing", ""), 404, "resource_missing", "payment_intent");
    }

    /** T116-43, with the client of the order service. */
    @Test
    void theStripeClientReadsAndListsRefunds() throws StripeException {
        String intentId = requests.paidIntent(label, 1000);
        requests.refunded(intentId, "&amount=600");
        String newest = requests.refunded(intentId, "&amount=400").path("id").asString("");

        Refund read = stripeMock.client().v1().refunds().retrieve(newest);
        StripeCollection<Refund> list = stripeMock
                .client()
                .v1()
                .refunds()
                .list(RefundListParams.builder()
                        .setPaymentIntent(intentId)
                        .setLimit(1L)
                        .build());

        assertThat(read.getAmount()).isEqualTo(400L);
        assertThat(list.getData()).extracting(Refund::getId).containsExactly(newest);
        assertThat(list.getHasMore()).isTrue();
    }

    /** T116-05 to T116-07 for the list and retrieve (api.md 2.2, 3.6 and 3.7). The objects do not exist. */
    @ParameterizedTest(name = "{0}: {1} {2}")
    @CsvSource(
            nullValues = "none",
            value = {
                "?limit=5, parameter_missing, payment_intent",
                "?payment_intent=pi_missing&limit=0, parameter_invalid_integer, limit",
                "?payment_intent=pi_missing&limit=101, parameter_invalid_integer, limit",
                "?payment_intent=pi_missing&limit=abc, parameter_invalid_integer, limit",
                "?payment_intent=pi_missing&zzz=1, parameter_unknown, zzz",
                "?payment_intent=pi_missing&metadata[a]=b, parameter_unknown, metadata[a]",
                "?payment_intent=pi_missing&starting_after=re_1, none, starting_after",
                "?payment_intent=pi_missing&ending_before=re_1, none, ending_before",
                "/re_missing?limit=5, parameter_unknown, limit"
            })
    void aBadParameterOfAReadGives400(String pathEnd, @Nullable String code, String param) {
        assertError(http.send("GET", RefundRequests.REFUNDS + pathEnd, null), 400, code, param);
    }

    /** T116-07 for the list. */
    @ParameterizedTest
    @ValueSource(strings = {"starting_after=re_1", "ending_before=re_1"})
    void anUnsupportedFeatureOfTheListIsRefusedByName(String parameter) {
        assertThat(json(requests.list("pi_missing", "&" + parameter).body())
                        .path("error")
                        .path("message")
                        .asString(""))
                .startsWith("stripe-mock does not support " + parameter)
                .contains("api.md");
    }
}
