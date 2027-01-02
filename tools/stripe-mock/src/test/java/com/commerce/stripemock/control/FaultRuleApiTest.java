package com.commerce.stripemock.control;

import static com.commerce.stripemock.support.ControlHttp.ruleBody;
import static com.commerce.stripemock.support.RawStripeHttp.header;
import static com.commerce.stripemock.support.RawStripeHttp.json;
import static org.assertj.core.api.Assertions.assertThat;

import com.commerce.stripemock.support.ControlHttp;
import com.commerce.stripemock.support.StripeMockTestApplication;
import com.commerce.stripemock.support.TestKeys;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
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

/** The endpoints for fault rules (api.md, section 6). {@link ControlHttp} checks each reply against the contract (T119-03). */
class FaultRuleApiTest {

    private static final String FAULTS = "/_control/faults";
    private static final String ERROR_429 = "{\"type\": \"error\", \"status\": 429}";

    private static StripeMockTestApplication stripeMock;
    private static ControlHttp control;

    private final TestKeys keys;

    FaultRuleApiTest(TestInfo test) {
        this.keys = new TestKeys(test);
    }

    @BeforeAll
    static void start() {
        stripeMock = StripeMockTestApplication.start();
        control = new ControlHttp(stripeMock);
    }

    @AfterAll
    static void stop() {
        stripeMock.close();
    }

    /** T119-01 */
    @Test
    void theRulesOfALabelAreListedOldestFirstAndOneCanBeDeleted() {
        String label = keys.next();
        String first = control.addRule(label, "payment_intent.confirm", ERROR_429, 2);
        String second = control.addRule(label, "payment_intent.create", "{\"type\": \"error\", \"status\": 500}", 1);
        String third = control.addRule(label, "refund.create", "{\"type\": \"error\", \"status\": 403}", 1);
        control.addRule(keys.next(), "refund.create", ERROR_429, 1);

        assertThat(ids(label)).containsExactly(first, second, third);

        assertThat(control.send("DELETE", FAULTS + "/" + second, null).statusCode())
                .isEqualTo(204);

        assertThat(ids(label)).containsExactly(first, third);
    }

    /** T119-01 */
    @Test
    void aNewRuleGetsAnIdATimeAndAllItsUses() {
        String label = keys.next();
        Instant before = Instant.now().minusSeconds(1);

        HttpResponse<String> reply =
                control.send("POST", FAULTS, ruleBody(label, "payment_intent.confirm", ERROR_429, 3));

        JsonNode rule = json(reply.body());
        assertThat(UUID.fromString(rule.path("id").asString("")).version()).isEqualTo(7);
        assertThat(rule.path("scenario").asString("")).isEqualTo(label);
        assertThat(rule.path("times").asInt()).isEqualTo(3);
        assertThat(rule.path("remaining").asInt()).isEqualTo(3);
        assertThat(Instant.parse(rule.path("createdAt").asString(""))).isBetween(before, Instant.now());
        assertThat(control.rules(label)).containsExactly(rule);
    }

    @Test
    void timesIsOneWhenItIsNotSent() {
        String body = """
                {"scenario": "%s", "operation": "refund.list", "action": {"type": "error", "status": 429}}""".formatted(keys.next());
        assertThat(control.contract().ruleBodyErrors(body)).isEmpty();

        JsonNode rule = json(control.send("POST", FAULTS, body).body());

        assertThat(rule.path("times").asInt()).isEqualTo(1);
        assertThat(rule.path("remaining").asInt()).isEqualTo(1);
    }

    @Test
    void aLabelWithNoRulesGivesAnEmptyList() {
        assertThat(control.rules(keys.next())).isEmpty();
    }

    /** api.md 6.2: each action that the contract allows is stored and comes back as it was sent. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            payment_intent.create                 | {"type":"delay","phase":"before_processing","millis":1}
            payment_intent.confirm                | {"type":"delay","phase":"after_processing","millis":2147483647}
            payment_intent.retrieve               | {"type":"error","status":500}
            payment_intent.cancel                 | {"type":"error","status":429}
            refund.create                         | {"type":"error","status":400,"code":"charge_already_refunded"}
            refund.retrieve                       | {"type":"error","status":400}
            refund.list                           | {"type":"error","status":403}
            refund.list                           | {"type":"error","status":403,"code":"any_code"}
            webhook.payment_intent.succeeded      | {"type":"drop"}
            webhook.payment_intent.payment_failed | {"type":"duplicate","count":2}
            webhook.payment_intent.canceled       | {"type":"delay","millis":5000}
            webhook.refund.created                | {"type":"drop"}
            webhook.refund.updated                | {"type":"drop"}
            webhook.refund.failed                 | {"type":"drop"}
            """)
    void eachAllowedRuleIsStoredAsItWasSent(String operation, String action) {
        String label = keys.next();

        control.addRule(label, operation, action, 1);

        JsonNode rule = control.rules(label).getFirst();
        assertThat(rule.path("operation").asString("")).isEqualTo(operation);
        assertThat(rule.path("action")).isEqualTo(json(action));
    }

    /** T119-02. The contract must refuse the same bodies, so that a list of our own cannot hide a mistake. */
    @ParameterizedTest
    @MethodSource("badBodies")
    void aBadRuleBodyGives400WithItsViolations(String body, List<String> violations) {
        assertThat(control.contract().ruleBodyErrors(body)).isNotEmpty();

        assertInvalid(control.send("POST", FAULTS, body), violations);
    }

    static Stream<Arguments> badBodies() {
        return Stream.of(
                bad("{}", "scenario REQUIRED", "operation REQUIRED", "action REQUIRED"),
                bad(ruleBody("", "refund.list", ERROR_429, 1), "scenario INVALID"),
                bad(ruleBody("x".repeat(501), "refund.list", ERROR_429, 1), "scenario INVALID"),
                bad(ruleBody("s", "refund.list", ERROR_429, 0), "times INVALID"),
                bad(ruleBody("s", "refund.delete", ERROR_429, 1), "operation INVALID"),
                // The action itself.
                bad(v1("{}"), "action.type REQUIRED"),
                bad(v1("{\"type\":\"decline\"}"), "action.type INVALID"),
                bad(v1("{\"type\":\"drop\"}"), "action.type NOT_ALLOWED"),
                bad(v1("{\"type\":\"duplicate\",\"count\":1}"), "action.type NOT_ALLOWED"),
                bad(webhook("{\"type\":\"error\",\"status\":500}"), "action.type NOT_ALLOWED"),
                // A member that is missing.
                bad(v1("{\"type\":\"delay\"}"), "action.phase REQUIRED", "action.millis REQUIRED"),
                bad(v1("{\"type\":\"error\"}"), "action.status REQUIRED"),
                bad(webhook("{\"type\":\"delay\"}"), "action.millis REQUIRED"),
                bad(webhook("{\"type\":\"duplicate\"}"), "action.count REQUIRED"),
                // A value that is out of range.
                bad(v1("{\"type\":\"delay\",\"phase\":\"later\",\"millis\":1}"), "action.phase INVALID"),
                bad(v1("{\"type\":\"delay\",\"phase\":\"after_processing\",\"millis\":0}"), "action.millis INVALID"),
                bad(v1("{\"type\":\"error\",\"status\":404}"), "action.status INVALID"),
                bad(v1("{\"type\":\"error\",\"status\":400,\"code\":\"\"}"), "action.code INVALID"),
                bad(webhook("{\"type\":\"duplicate\",\"count\":0}"), "action.count INVALID"),
                // A member that this action does not have.
                bad(
                        webhook("{\"type\":\"delay\",\"phase\":\"before_processing\",\"millis\":1}"),
                        "action.phase NOT_ALLOWED"),
                bad(v1("{\"type\":\"error\",\"status\":429,\"code\":\"c\"}"), "action.code NOT_ALLOWED"),
                bad(v1("{\"type\":\"error\",\"status\":500,\"code\":\"c\"}"), "action.code NOT_ALLOWED"),
                bad(v1("{\"type\":\"error\",\"millis\":1}"), "action.status REQUIRED", "action.millis NOT_ALLOWED"),
                bad(
                        webhook("{\"type\":\"drop\",\"status\":500,\"count\":1,\"code\":\"c\"}"),
                        "action.status NOT_ALLOWED",
                        "action.count NOT_ALLOWED",
                        "action.code NOT_ALLOWED"),
                // JSON that does not fit. Only the first one is reported.
                bad(v1("{\"type\":\"error\",\"status\":429,\"reason\":\"x\"}"), "action.reason UNKNOWN"),
                bad("{\"scenario\":\"s\",\"label\":\"s\"}", "label UNKNOWN"),
                bad(ruleBody("s", "refund.list", "\"error\"", 1), "action INVALID"),
                bad("{\"scenario\":42}", "scenario INVALID"),
                bad("{\"scenario\":\"s\",\"times\":\"1\"}", "times INVALID"),
                bad("{\"scenario\":\"s\",\"times\":1.5}", "times INVALID"),
                bad("{\"scenario\":\"s\",\"times\":2147483648}", "times INVALID"),
                bad("{\"scenario\":\"s\",\"operation\":1}", "operation INVALID"),
                bad(v1("{\"type\":1}"), "action.type INVALID"),
                // A null counts as a member that was not sent.
                bad("{\"scenario\":null}", "scenario REQUIRED", "operation REQUIRED", "action REQUIRED"),
                bad("[]", "body INVALID"),
                bad("null", "body INVALID"));
    }

    @Test
    void aBodyThatIsNotJsonIsRefused() {
        assertInvalid(control.send("POST", FAULTS, "{\"scenario\":"), List.of("body INVALID"));
        assertInvalid(control.send("POST", FAULTS, null), List.of("body INVALID"));
        assertInvalid(
                control.sendUnchecked("POST", FAULTS, "application/x-www-form-urlencoded", "scenario=s"),
                List.of("body INVALID"));
    }

    @Test
    void aBadPathOrQueryValueIsRefused() {
        assertInvalid(control.send("GET", FAULTS, null), List.of("scenario REQUIRED"));
        assertInvalid(control.send("GET", FAULTS + "?scenario=", null), List.of("scenario INVALID"));
        assertInvalid(control.send("GET", FAULTS + "?scenario=" + "x".repeat(501), null), List.of("scenario INVALID"));
        assertInvalid(control.send("DELETE", FAULTS + "/not-a-uuid", null), List.of("id INVALID"));
        assertInvalid(
                control.send("DELETE", "/_control/scenarios/" + "x".repeat(501), null), List.of("scenario INVALID"));
    }

    /** PostgreSQL cannot store this character, so without a check the reply would be a 500. */
    @Test
    void aZeroCharacterIsRefused() {
        String zero = "\\u0000";

        assertInvalid(
                control.send("POST", FAULTS, ruleBody("s" + zero, "refund.list", ERROR_429, 1)),
                List.of("scenario INVALID"));
        assertInvalid(
                control.send("POST", FAULTS, v1("{\"type\":\"error\",\"status\":400,\"code\":\"c" + zero + "\"}")),
                List.of("action.code INVALID"));
        assertInvalid(control.send("GET", FAULTS + "?scenario=%00", null), List.of("scenario INVALID"));
    }

    /** T119-02 */
    @Test
    void theDeleteOfAnUnknownRuleGives404() {
        HttpResponse<String> reply = control.send("DELETE", FAULTS + "/0193f000-0000-7000-8000-0000000000a1", null);

        assertProblem(reply, 404, "fault-rule-not-found", "FAULT_RULE_NOT_FOUND");
    }

    /** lld.md 7.4, L38: not the error body of Stripe. */
    @ParameterizedTest
    @ValueSource(strings = {"GET /_control", "GET /_control/unknown", "PUT /_control/faults", "GET /_control/faults/1"})
    void anUnknownPathOrMethodGivesA404Problem(String call) {
        String[] parts = call.split(" ", 2);

        HttpResponse<String> reply = control.sendUnchecked(parts[0], parts[1], "application/json", null);

        assertProblem(reply, 404, "not-found", "NOT_FOUND");
    }

    /** T119-19, the part for rules. A second delete is also good. */
    @Test
    void aScenarioIsDeletedWithAllItsRulesAndNoOthers() {
        String label = keys.next();
        String otherLabel = keys.next();
        control.addRule(label, "refund.list", ERROR_429, 1);
        control.addRule(label, "refund.create", ERROR_429, 1);
        String otherRule = control.addRule(otherLabel, "refund.list", ERROR_429, 1);

        for (int call = 1; call <= 2; call++) {
            assertThat(control.send("DELETE", "/_control/scenarios/" + label, null)
                            .statusCode())
                    .isEqualTo(204);
        }

        assertThat(control.rules(label)).isEmpty();
        assertThat(ids(otherLabel)).containsExactly(otherRule);
    }

    private static List<String> ids(String label) {
        return control.rules(label).stream()
                .map(rule -> rule.path("id").asString(""))
                .toList();
    }

    private static Arguments bad(String body, String... violations) {
        return Arguments.of(body, List.of(violations));
    }

    private static String v1(String action) {
        return ruleBody("s", "payment_intent.confirm", action, 1);
    }

    private static String webhook(String action) {
        return ruleBody("s", "webhook.refund.created", action, 1);
    }

    private static void assertInvalid(HttpResponse<String> reply, List<String> violations) {
        JsonNode problem = assertProblem(reply, 400, "invalid-request", "INVALID_REQUEST");
        assertThat(problem.path("violations")
                        .valueStream()
                        .map(violation -> violation.path("field").asString("") + " "
                                + violation.path("code").asString("")))
                .containsExactlyInAnyOrderElementsOf(violations);
    }

    private static JsonNode assertProblem(HttpResponse<String> reply, int status, String type, String code) {
        assertThat(reply.statusCode()).as(reply.body()).isEqualTo(status);
        assertThat(header(reply, "Content-Type")).isEqualTo("application/problem+json");
        JsonNode problem = json(reply.body());
        assertThat(problem.path("type").asString("")).isEqualTo("urn:commerce:problem:" + type);
        assertThat(problem.path("code").asString("")).isEqualTo(code);
        assertThat(problem.path("status").asInt()).isEqualTo(status);
        return problem;
    }
}
