package com.commerce.stripemock.stripeapi;

import com.commerce.stripemock.platform.StripeMockProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Objects;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.filter.OncePerRequestFilter;

/** Refuses a /v1 call without the API key. It never logs the key. */
class StripeApiAuthFilter extends OncePerRequestFilter {

    private final byte[] expectedAuthorization;
    private final StripeReplies replies;

    StripeApiAuthFilter(StripeMockProperties properties, StripeReplies replies) {
        this.expectedAuthorization = ("Bearer " + properties.apiKey()).getBytes(StandardCharsets.UTF_8);
        this.replies = replies;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String authorization = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (authorization == null) {
            refuse(response, StripeException.missingApiKey());
            return;
        }
        if (!MessageDigest.isEqual(authorization.getBytes(StandardCharsets.UTF_8), expectedAuthorization)) {
            refuse(response, StripeException.invalidApiKey(lastFour(authorization)));
            return;
        }
        filterChain.doFilter(request, response);
    }

    /** The key without its scheme, for example without {@code Bearer}. */
    static String apiKeyOf(String authorization) {
        return authorization.substring(authorization.lastIndexOf(' ') + 1);
    }

    /** The last 4 characters of the key. A short key gives none, so it is never echoed in full. */
    private static String lastFour(String authorization) {
        String key = apiKeyOf(authorization);
        return key.length() < 8 ? "" : key.substring(key.length() - 4);
    }

    /** A filter returns nothing, so it copies the reply to the servlet response itself. */
    private void refuse(HttpServletResponse response, StripeException refused) throws IOException {
        ResponseEntity<String> reply = replies.toResponse(replies.of(refused));

        response.setStatus(reply.getStatusCode().value());
        reply.getHeaders().forEach((name, values) -> values.forEach(value -> response.addHeader(name, value)));
        response.getOutputStream().write(Objects.requireNonNull(reply.getBody()).getBytes(StandardCharsets.UTF_8));
    }
}
