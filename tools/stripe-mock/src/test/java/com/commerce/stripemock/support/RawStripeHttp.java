package com.commerce.stripemock.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** A request that {@code stripe-java} cannot send, or a reply that a test reads byte for byte (spec.md 7.1, seam 3). */
public final class RawStripeHttp {

    private static final Duration LIMIT = Duration.ofSeconds(10);
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(LIMIT)
            .build();
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final StripeMockTestApplication stripeMock;

    public RawStripeHttp(StripeMockTestApplication stripeMock) {
        this.stripeMock = stripeMock;
    }

    /** With the valid API key. A {@code null} body sends none. */
    public HttpResponse<String> send(String method, String path, @Nullable String form) {
        return sendAs("Bearer " + stripeMock.property("stripe-mock.api-key"), method, path, form);
    }

    /** With this {@code Authorization} header, or without one. */
    public HttpResponse<String> sendAs(
            @Nullable String authorization, String method, String path, @Nullable String form) {
        HttpRequest.Builder request = HttpRequest.newBuilder(stripeMock.url(path))
                .timeout(LIMIT)
                .method(
                        method,
                        form == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(form));
        if (form != null) {
            request.header("Content-Type", "application/x-www-form-urlencoded");
        }
        if (authorization != null) {
            request.header("Authorization", authorization);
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

    public static JsonNode json(String body) {
        return JSON.readTree(body);
    }

    /**
     * Checks the status and Stripe's error body (api.md 2.6), and gives the {@code error} object. A {@code null} code
     * or param means that the member is left out.
     */
    public static JsonNode assertError(
            HttpResponse<String> reply, int status, @Nullable String code, @Nullable String param) {
        assertThat(reply.statusCode()).as(reply.body()).isEqualTo(status);
        JsonNode error = json(reply.body()).path("error");
        assertThat(error.path("type").asString("")).as(reply.body()).isEqualTo("invalid_request_error");
        assertThat(error.path("message").asString("")).as(reply.body()).isNotBlank();
        assertMember(error, "code", code);
        assertMember(error, "param", param);
        return error;
    }

    private static void assertMember(JsonNode error, String name, @Nullable String expected) {
        if (expected == null) {
            assertThat(error.has(name)).as("%s in %s", name, error).isFalse();
        } else {
            assertThat(error.path(name).asString(""))
                    .as("%s in %s", name, error)
                    .isEqualTo(expected);
        }
    }
}
