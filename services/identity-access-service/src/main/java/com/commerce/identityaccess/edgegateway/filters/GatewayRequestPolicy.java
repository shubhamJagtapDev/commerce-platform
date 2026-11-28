package com.commerce.identityaccess.edgegateway.filters;

import com.commerce.identityaccess.edgegateway.GatewayRequestRejectedException;
import com.commerce.identityaccess.edgegateway.config.GatewayRouteSpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.servlet.function.ServerRequest;

public final class GatewayRequestPolicy {
    private static final List<String> RELAYED_HEADERS =
            List.of(HttpHeaders.ACCEPT, HttpHeaders.CONTENT_TYPE, "Idempotency-Key");

    private GatewayRequestPolicy() {}

    public static void enforceLimits(ServerRequest request, GatewayRouteSpec route, boolean requiresBody) {
        long contentLength = request.headers().contentLength().orElse(-1);
        if ((requiresBody && contentLength < 0)
                || contentLength > route.maxRequestBytes()
                || (!requiresBody && hasBody(request, contentLength))) {
            throw new GatewayRequestRejectedException(HttpStatus.CONTENT_TOO_LARGE, "REQUEST_TOO_LARGE");
        }
        long headerBytes = request.headers().asHttpHeaders().headerSet().stream()
                .mapToLong(entry -> entry.getKey().getBytes(StandardCharsets.UTF_8).length
                        + entry.getValue().stream()
                                .mapToLong(value -> value.getBytes(StandardCharsets.UTF_8).length)
                                .sum())
                .sum();
        if (headerBytes > route.maxHeaderBytes()) {
            throw new GatewayRequestRejectedException(HttpStatus.CONTENT_TOO_LARGE, "REQUEST_TOO_LARGE");
        }
    }

    private static boolean hasBody(ServerRequest request, long contentLength) {
        if (contentLength > 0
                || !request.headers().header(HttpHeaders.TRANSFER_ENCODING).isEmpty()) {
            return true;
        }
        try {
            return !request.servletRequest().getInputStream().isFinished();
        } catch (IOException exception) {
            throw new GatewayRequestRejectedException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", exception);
        }
    }

    public static HttpHeaders relayHeaders(ServerRequest request, GatewayRouteSpec route, String accessToken) {
        HttpHeaders approved = new HttpHeaders();
        for (String header : RELAYED_HEADERS) {
            List<String> values = request.headers().header(header);
            if (!values.isEmpty()) {
                approved.put(header, values);
            }
        }
        approved.setBearerAuth(accessToken);
        approved.set("X-Correlation-Id", UUID.randomUUID().toString());
        approved.set("X-Request-Deadline-Millis", Long.toString(route.deadline().toMillis()));
        return approved;
    }

    public static ServerRequest withHeaders(ServerRequest request, HttpHeaders approved) {
        return ServerRequest.from(request)
                .headers(headers -> {
                    headers.clear();
                    headers.putAll(approved);
                })
                .build();
    }
}
