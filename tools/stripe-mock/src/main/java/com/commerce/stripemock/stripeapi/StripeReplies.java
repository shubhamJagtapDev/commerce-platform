package com.commerce.stripemock.stripeapi;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * The only class that makes reply text and HTTP responses (lld.md, section 3.6).
 */
@Component
public class StripeReplies {
    private static final String SHOULD_RETRY = "Stripe-Should-Retry";

    private final JsonMapper jsonMapper;

    public StripeReplies(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    public StripeReply of(StripeException exception) {
        String body = jsonMapper.writeValueAsString(new ErrorBody(exception.error()));
        return new StripeReply(exception.statusCode(), body, null);
    }

    public StripeReply ok(Object reply, String objectId) {
        return new StripeReply(200, jsonMapper.writeValueAsString(reply), objectId);
    }

    public ResponseEntity<String> toResponse(StripeReply reply) {
        ResponseEntity.BodyBuilder response =
                ResponseEntity.status(reply.statusCode()).contentType(MediaType.APPLICATION_JSON);
        switch (reply.statusCode()) {
            case 400, 401, 402, 403, 404 -> response.header(SHOULD_RETRY, "false");
            case 409 -> response.header(SHOULD_RETRY, "true");
            default -> {}
        }
        return response.body(reply.body());
    }

    /**
     * Sends the saved text unchanged, with the headers that mark a replay. {@link StripeHeadersFilter} already set a new
     * {@code Request-Id}.
     */
    public ResponseEntity<String> toReplay(StripeReply saved, String originalRequestId) {
        ResponseEntity<String> savedResponse = toResponse(saved);
        return ResponseEntity.status(savedResponse.getStatusCode())
                .headers(savedResponse.getHeaders())
                .header("Idempotent-Replayed", "true")
                .header("Original-Request", originalRequestId)
                .body(savedResponse.getBody());
    }

    private record ErrorBody(StripeError error) {}
}
