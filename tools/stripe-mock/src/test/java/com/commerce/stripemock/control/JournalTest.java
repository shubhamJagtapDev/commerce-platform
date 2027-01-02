package com.commerce.stripemock.control;

import static com.commerce.stripemock.support.Payments.createdId;
import static com.commerce.stripemock.support.RawStripeHttp.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.commerce.stripemock.StripeMockDatabase;
import com.commerce.stripemock.support.ControlHttp;
import com.commerce.stripemock.support.IdempotencyRows;
import com.commerce.stripemock.support.Payments;
import com.commerce.stripemock.support.RawStripeHttp;
import com.commerce.stripemock.support.RowLock;
import com.commerce.stripemock.support.StripeMockTestApplication;
import com.commerce.stripemock.support.StripeRows;
import com.commerce.stripemock.support.TestKeys;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import tools.jackson.databind.JsonNode;

/** What a test reads in the journal of its label (spec.md, section 8.6, and api.md, section 6.4). */
class JournalTest {

    private static final String INTENTS = "/v1/payment_intents";
    private static final String REFUNDS = "/v1/refunds";
    private static final String CREATE = "payment_intent.create";
    private static final String CONFIRM = "payment_intent.confirm";
    private static final String RETRIEVE = "payment_intent.retrieve";
    private static final String ERROR_429 = "{\"type\": \"error\", \"status\": 429}";
    private static final String UNKNOWN_INTENT = "pi_000000000000000000000000";
    private static final Duration LIMIT = Duration.ofSeconds(10);

    private static StripeMockTestApplication stripeMock;
    private static ControlHttp control;
    private static RawStripeHttp http;
    private static Payments payments;
    private static StripeRows rows;

    private final TestKeys keys;
    private final String label;

    /** One {@code call} entry, without its time. */
    private record Call(
            String operation,
            @Nullable String objectId,
            @Nullable String key,
            boolean replayed,
            int status,
            @Nullable String ruleId) {}

    /** One {@code delivery} entry, without its time. */
    private record Delivery(
            String eventId,
            String eventType,
            int tryNumber,
            @Nullable Integer replyStatus,
            @Nullable String failure,
            @Nullable String ruleId) {}

    JournalTest(TestInfo test) {
        this.keys = new TestKeys(test);
        this.label = keys.next();
    }

    @BeforeAll
    static void start() {
        stripeMock = StripeMockTestApplication.start();
        control = new ControlHttp(stripeMock);
        http = new RawStripeHttp(stripeMock);
        payments = new Payments(http);
        rows = new StripeRows(stripeMock);
    }

    @AfterAll
    static void stop() {
        stripeMock.close();
    }

    /** T119-12 */
    @Test
    void theCallsComeInTimeOrderWithKeyStatusReplayAndRule() {
        String key = keys.next();
        String intentId = payments.newIntent(label);
        String ruleId = control.addRule(label, CONFIRM, ERROR_429, 1);
        payments.confirm(key, intentId);
        payments.confirm(key, intentId);
        payments.confirm(key, intentId);
        http.send("GET", INTENTS + "/" + intentId, null);

        assertThat(calls(label))
                .containsExactly(
                        new Call(CREATE, intentId, null, false, 200, null),
                        new Call(CONFIRM, intentId, key, false, 429, ruleId),
                        new Call(CONFIRM, intentId, key, false, 200, null),
                        new Call(CONFIRM, intentId, key, true, 200, null),
                        new Call(RETRIEVE, intentId, null, false, 200, null));
        assertThat(times(label)).isSorted();
    }

    /** T119-12. The label of a create and of a refund can be in the request, so a call that finds no object has one too. */
    @Test
    void theCallsThatFailAreThereToo() {
        String usedKey = keys.next();
        new IdempotencyRows(stripeMock).insertClaim(usedKey, """
                POST
                /v1/payment_intents
                amount=1000
                currency=inr
                metadata[scenario]=%s
                """.formatted(label));
        String otherBodyKey = keys.next();
        new IdempotencyRows(stripeMock).insertClaim(otherBodyKey, "the text of another call");
        String createForm = "amount=1000&currency=inr&metadata[scenario]=" + label;
        String intentId = payments.newIntent(label);

        int conflict = http.sendWithKey(usedKey, "POST", INTENTS, createForm).statusCode();
        int otherBody =
                http.sendWithKey(otherBodyKey, "POST", INTENTS, createForm).statusCode();
        int unknown = http.send("POST", REFUNDS, "payment_intent=" + UNKNOWN_INTENT + "&metadata[scenario]=" + label)
                .statusCode();
        int declined =
                payments.confirm(null, intentId, "pm_card_chargeDeclined").statusCode();

        assertThat(List.of(conflict, otherBody, unknown, declined)).containsExactly(409, 400, 404, 402);
        assertThat(calls(label))
                .containsExactly(
                        new Call(CREATE, intentId, null, false, 200, null),
                        new Call(CREATE, null, usedKey, false, 409, null),
                        new Call(CREATE, null, otherBodyKey, false, 400, null),
                        new Call("refund.create", null, null, false, 404, null),
                        new Call(CONFIRM, intentId, null, false, 402, null));
    }

    @Test
    void eachOperationIsThereWithItsObject() {
        String paidIntentId = payments.newIntent(label);
        payments.confirm(null, paidIntentId);
        String refundId = createdId(http.send("POST", REFUNDS, "payment_intent=" + paidIntentId));
        http.send("GET", REFUNDS + "/" + refundId, null);
        http.send("GET", REFUNDS + "?payment_intent=" + paidIntentId, null);
        String openIntentId = payments.newIntent(label);
        http.send("GET", INTENTS + "/" + openIntentId, null);
        http.send("POST", INTENTS + "/" + openIntentId + "/cancel", "");

        assertThat(calls(label))
                .containsExactly(
                        new Call(CREATE, paidIntentId, null, false, 200, null),
                        new Call(CONFIRM, paidIntentId, null, false, 200, null),
                        new Call("refund.create", refundId, null, false, 200, null),
                        new Call("refund.retrieve", refundId, null, false, 200, null),
                        new Call("refund.list", paidIntentId, null, false, 200, null),
                        new Call(CREATE, openIntentId, null, false, 200, null),
                        new Call(RETRIEVE, openIntentId, null, false, 200, null),
                        new Call("payment_intent.cancel", openIntentId, null, false, 200, null));
    }

    /** {@code at} is the arrival: the confirm ends last, but it came first. */
    @Test
    void aSlowCallIsAtTheTimeOfItsArrival() throws Exception {
        String intentId = payments.newIntent(label);

        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<HttpResponse<String>> slow;
            try (RowLock lock = RowLock.ofIntent(stripeMock, intentId)) {
                slow = threads.submit(() -> payments.confirm(null, intentId));
                lock.awaitWaitingCalls(1);
                http.send("GET", INTENTS + "/" + intentId, null);
                assertThat(calls(label)).extracting(Call::operation).containsExactly(CREATE, RETRIEVE);
            }
            assertThat(slow.get().statusCode()).isEqualTo(200);
        }

        assertThat(calls(label)).extracting(Call::operation).containsExactly(CREATE, CONFIRM, RETRIEVE);
    }

    /** flows.md 11: no label means no entry, and a bad parameter stops before the journal. */
    @Test
    void aCallWithNoLabelOrABadParameterIsNotThere() {
        int before = journalRows();

        http.send("POST", INTENTS, "amount=1000&currency=inr");
        http.send("GET", INTENTS + "/" + UNKNOWN_INTENT, null);
        int badParameter = http.send("POST", INTENTS, "amount=x&currency=inr&metadata[scenario]=" + label)
                .statusCode();

        assertThat(badParameter).isEqualTo(400);
        assertThat(journalRows()).isEqualTo(before);
        assertThat(calls(label)).isEmpty();
    }

    /** T119-13, the demo of COM-155. */
    @Test
    void theObjectsOfTheLabelAreThereAsTheyAreNow() {
        String paidIntentId = payments.newIntent(label);
        payments.confirm(null, paidIntentId, "pm_card_chargeDeclined");
        payments.confirm(null, paidIntentId);
        String refundId = createdId(http.send("POST", REFUNDS, "payment_intent=" + paidIntentId + "&amount=100"));
        String failedRefundId = createdId(http.send("POST", REFUNDS, "payment_intent=" + paidIntentId + "&amount=200"));
        rows.failRefund(failedRefundId);
        String openIntentId = payments.newIntent(label);
        payments.newIntent(keys.next());

        JsonNode objects = journal(label).path("objects");

        assertThat(texts(objects, "paymentIntents", "id", "status"))
                .containsExactly(List.of(paidIntentId, "succeeded"), List.of(openIntentId, "requires_payment_method"));
        var charges = rows.charges(paidIntentId);
        assertThat(texts(objects, "charges", "id", "paymentIntent", "status"))
                .containsExactly(
                        List.of(charges.getFirst().id(), paidIntentId, "failed"),
                        List.of(charges.getLast().id(), paidIntentId, "succeeded"));
        assertThat(texts(objects, "refunds", "id", "paymentIntent", "status"))
                .containsExactly(
                        List.of(refundId, paidIntentId, "succeeded"), List.of(failedRefundId, paidIntentId, "failed"));
    }

    /** A refund can have its own label. Its charge still belongs to the label of the intent. */
    @Test
    void aRefundWithItsOwnLabelIsInTheJournalOfThatLabel() {
        String refundLabel = keys.next();
        String intentId = payments.newIntent(label);
        payments.confirm(null, intentId);
        String refundId = createdId(
                http.send("POST", REFUNDS, "payment_intent=" + intentId + "&metadata[scenario]=" + refundLabel));

        JsonNode ofRefund = journal(refundLabel).path("objects");
        JsonNode ofIntent = journal(label).path("objects");

        assertThat(texts(ofRefund, "refunds", "id", "paymentIntent", "status"))
                .containsExactly(List.of(refundId, intentId, "succeeded"));
        assertThat(ofRefund.path("paymentIntents").size()).isZero();
        assertThat(ofRefund.path("charges").size()).isZero();
        assertThat(ofIntent.path("refunds").size()).isZero();
        assertThat(ofIntent.path("charges").size()).isEqualTo(1);
    }

    /** T119-13 */
    @Test
    void aLabelWithNoCallsGivesEmptyLists() {
        assertThat(journal(label)).isEqualTo(json("""
                {"scenario": "%s", "entries": [], "objects": {"paymentIntents": [], "charges": [], "refunds": []}}
                """.formatted(label)));
    }

    /** T119-19, the part for the journal. */
    @Test
    void afterTheDeleteOfTheRulesTheJournalStillNamesTheRule() {
        String intentId = payments.newIntent(label);
        String ruleId = control.addRule(label, CONFIRM, ERROR_429, 1);
        payments.confirm(null, intentId);

        control.send("DELETE", "/_control/scenarios/" + label, null);

        assertThat(control.rules(label)).isEmpty();
        assertThat(calls(label))
                .containsExactly(
                        new Call(CREATE, intentId, null, false, 200, null),
                        new Call(CONFIRM, intentId, null, false, 429, ruleId));
    }

    @Test
    void aSentWebhookIsBetweenTheCalls() {
        String intentId = payments.newIntent(label);
        payments.confirm(null, intentId);
        String eventId = awaitSends(rows, label, 1);
        http.send("GET", INTENTS + "/" + intentId, null);

        assertThat(kinds(label)).containsExactly("call", "call", "delivery", "call");
        assertThat(deliveries(control, label))
                .containsExactly(new Delivery(eventId, "payment_intent.succeeded", 1, 200, null, null));
        assertThat(times(label)).isSorted();
    }

    /** api.md 6.4. Without the order by ID, the calls would come first. The IDs are UUIDv7, so the oldest is the lowest. */
    @Test
    void entriesOfTheSameTimeAreInTheOrderOfTheirIds() {
        String intentId = payments.newIntent(label);
        payments.confirm(null, intentId);
        String eventId = awaitSends(rows, label, 1);
        http.send("GET", INTENTS + "/" + intentId, null);
        String time = "2026-01-01T00:00:00Z";
        var jdbc = stripeMock.jdbc();
        jdbc.sql("update stripe_mock.journal_entry set occurred_at = cast(? as timestamptz) where scenario_label = ?")
                .params(time, label)
                .update();
        jdbc.sql("update stripe_mock.webhook_delivery set attempted_at = cast(? as timestamptz) where event_id = ?")
                .params(time, eventId)
                .update();

        assertThat(kinds(label)).containsExactly("call", "call", "delivery", "call");
    }

    /** With its own database, because the answers of the receiver are for the events of this test only. */
    @Test
    void eachTryOfAWebhookIsThereWithItsStatusOrItsFailure() {
        try (var ownStripeMock = StripeMockTestApplication.start(
                "--STRIPE_MOCK_DB_URL=" + StripeMockDatabase.newDatabase().getUrl(),
                "--stripe-mock.webhook.poll-interval=50ms",
                "--stripe-mock.webhook.retry-backoff=100ms,100ms",
                "--stripe-mock.webhook.connect-timeout=2s",
                "--stripe-mock.webhook.reply-timeout=300ms")) {
            ownStripeMock.receiver().answerNextWith(500, Duration.ZERO);
            ownStripeMock.receiver().answerNextWith(200, Duration.ofSeconds(30));
            var ownPayments = new Payments(new RawStripeHttp(ownStripeMock));
            String intentId = ownPayments.newIntent(label);
            ownPayments.confirm(null, intentId);

            String eventId = awaitSends(new StripeRows(ownStripeMock), label, 3);

            String type = "payment_intent.succeeded";
            assertThat(deliveries(new ControlHttp(ownStripeMock), label))
                    .containsExactly(
                            new Delivery(eventId, type, 1, 500, null, null),
                            new Delivery(eventId, type, 2, null, "timeout", null),
                            new Delivery(eventId, type, 3, 200, null, null));
        }
    }

    @Test
    void aLabelThatIsTooLongIsRefused() {
        HttpResponse<String> reply = control.send("GET", path("x".repeat(501)), null);

        assertThat(reply.statusCode()).isEqualTo(400);
        assertThat(json(reply.body()).path("violations")).isEqualTo(json("""
                [{"field": "scenario", "code": "INVALID"}]"""));
    }

    /** Waits for this number of finished sends of the only event of the label, and gives the ID of the event. */
    private static String awaitSends(StripeRows rows, String label, int sends) {
        String eventId = rows.events(label).getFirst().id();
        await().atMost(LIMIT)
                .pollInterval(Duration.ofMillis(20))
                .until(() -> rows.deliveries(eventId).size() == sends);
        return eventId;
    }

    private static String path(String label) {
        return "/_control/scenarios/" + label + "/journal";
    }

    private static JsonNode journal(ControlHttp control, String label) {
        HttpResponse<String> reply = control.send("GET", path(label), null);
        assertThat(reply.statusCode()).as(reply.body()).isEqualTo(200);
        return json(reply.body());
    }

    private static JsonNode journal(String label) {
        return journal(control, label);
    }

    private static List<JsonNode> entries(ControlHttp control, String label, String kind) {
        return journal(control, label)
                .path("entries")
                .valueStream()
                .filter(entry -> kind.equals(entry.path("kind").asString("")))
                .toList();
    }

    private static List<Call> calls(String label) {
        return entries(control, label, "call").stream()
                .map(entry -> new Call(
                        entry.path("operation").asString(""),
                        text(entry, "objectId"),
                        text(entry, "idempotencyKey"),
                        entry.path("replayed").asBoolean(),
                        entry.path("status").asInt(),
                        text(entry, "faultRuleId")))
                .toList();
    }

    private static List<Delivery> deliveries(ControlHttp control, String label) {
        return entries(control, label, "delivery").stream()
                .map(entry -> new Delivery(
                        entry.path("eventId").asString(""),
                        entry.path("eventType").asString(""),
                        entry.path("tryNumber").asInt(),
                        entry.path("replyStatus").isNull()
                                ? null
                                : entry.path("replyStatus").asInt(),
                        text(entry, "failure"),
                        text(entry, "faultRuleId")))
                .toList();
    }

    private static List<String> kinds(String label) {
        return journal(label)
                .path("entries")
                .valueStream()
                .map(entry -> entry.path("kind").asString(""))
                .toList();
    }

    private static List<Instant> times(String label) {
        return journal(label)
                .path("entries")
                .valueStream()
                .map(entry -> Instant.parse(entry.path("at").asString("")))
                .toList();
    }

    /** These members of each object in the list {@code name}. */
    private static List<List<String>> texts(JsonNode objects, String name, String... members) {
        return objects.path(name)
                .valueStream()
                .map(object -> List.of(members).stream()
                        .map(member -> object.path(member).asString(""))
                        .toList())
                .toList();
    }

    private static @Nullable String text(JsonNode entry, String member) {
        JsonNode value = entry.path(member);
        return value.isNull() ? null : value.asString("");
    }

    private static int journalRows() {
        return stripeMock
                .jdbc()
                .sql("select count(*) from stripe_mock.journal_entry")
                .query(Integer.class)
                .single();
    }
}
