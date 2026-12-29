package com.commerce.stripemock.stripeapi;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;

/**
 * One /v1 call. {@code idempotencyKey} is {@code null} when the call takes no claim: a {@code GET}, or a {@code POST}
 * without a key.
 */
@SuppressWarnings("ArrayRecordComponent") // Nothing compares two calls, so equals by reference does no harm.
public record StripeCall(
        String requestId, byte[] apiKeyHash, @Nullable String idempotencyKey, byte[] requestHash) {
    /**
     * Call this after the parameter checks: a bad parameter is reported before a key that is too long, and takes no
     * claim (api.md, section 2.3).
     */
    public static StripeCall of(HttpServletRequest request, StripeForm form) {
        // StripeHeadersFilter and StripeApiAuthFilter ran before, so both values are there.
        String requestId = (String) Objects.requireNonNull(request.getAttribute("Request-Id"));
        String authorization = Objects.requireNonNull(request.getHeader(HttpHeaders.AUTHORIZATION));

        return new StripeCall(
                requestId,
                Sha256Hasher.of(StripeApiAuthFilter.apiKeyOf(authorization)),
                keyOf(request),
                form.requestHash(request.getMethod(), request.getRequestURI()));
    }

    /** An empty header counts as no key (lld.md, section 17). A key on a {@code GET} has no effect, as on Stripe. */
    private static @Nullable String keyOf(HttpServletRequest request) {
        String idempotencyKey = request.getHeader("Idempotency-Key");
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            return null;
        }
        if (idempotencyKey == null || idempotencyKey.trim().isEmpty()) {
            return null;
        }
        if (idempotencyKey.length() > 255) {
            throw StripeException.keyTooLong(idempotencyKey.length());
        }
        return idempotencyKey.trim();
    }

    /** For the code that runs only when the call has a key. */
    public String requiredKey() {
        return Objects.requireNonNull(this.idempotencyKey);
    }

    public EventCaller eventCaller() {
        return new EventCaller(requestId, idempotencyKey);
    }
}
