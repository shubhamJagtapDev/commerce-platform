package com.commerce.stripemock.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/** Calls {@code /_control} as a test of the order service does. Each reply is also checked against the contract. */
public final class ControlHttp {

    private static final Duration LIMIT = Duration.ofSeconds(10);
    private static final HttpClient HTTP =
            HttpClient.newBuilder().connectTimeout(LIMIT).build();

    private final ControlContract contract = ControlContract.load();
    private final StripeMockTestApplication stripeMock;

    public ControlHttp(StripeMockTestApplication stripeMock) {
        this.stripeMock = stripeMock;
    }

    public ControlContract contract() {
        return contract;
    }

    public HttpResponse<String> send(String method, String path, @Nullable String json) {
        HttpResponse<String> reply = sendUnchecked(method, path, "application/json", json);
        contract.assertReply(method, path, reply);
        return reply;
    }

    /** For a path or a method that the contract does not have. */
    public HttpResponse<String> sendUnchecked(String method, String path, String contentType, @Nullable String body) {
        HttpRequest.Builder request = HttpRequest.newBuilder(stripeMock.url(path))
                .timeout(LIMIT)
                .method(
                        method,
                        body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (body != null) {
            request.header("Content-Type", contentType);
        }
        try {
            return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
    }

    /** Adds a rule and gives its ID. {@code action} is the JSON of the action. */
    public String addRule(String scenario, String operation, String action, int times) {
        String body = ruleBody(scenario, operation, action, times);
        assertThat(contract.ruleBodyErrors(body)).isEmpty();
        HttpResponse<String> reply = send("POST", "/_control/faults", body);
        assertThat(reply.statusCode()).as(reply.body()).isEqualTo(201);
        return RawStripeHttp.json(reply.body()).path("id").asString("");
    }

    public static String ruleBody(String scenario, String operation, String action, int times) {
        return """
                {"scenario": "%s", "operation": "%s", "action": %s, "times": %d}""".formatted(scenario, operation, action, times);
    }

    public List<JsonNode> rules(String scenario) {
        HttpResponse<String> reply = send("GET", "/_control/faults?scenario=" + scenario, null);
        assertThat(reply.statusCode()).as(reply.body()).isEqualTo(200);
        return RawStripeHttp.json(reply.body()).path("rules").valueStream().toList();
    }

    /** The uses that are left of each rule, the oldest rule first. */
    public List<Integer> remaining(String scenario) {
        return rules(scenario).stream()
                .map(rule -> rule.path("remaining").asInt(-1))
                .toList();
    }
}
