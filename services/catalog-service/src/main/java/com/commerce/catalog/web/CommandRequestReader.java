package com.commerce.catalog.web;

import com.commerce.catalog.application.CommandRequest;
import com.commerce.catalog.domain.RequestHash;
import com.commerce.catalog.problem.InvalidRequestException;
import com.commerce.catalog.problem.RequestTooLargeException;
import com.commerce.catalog.problem.UnsupportedMediaTypeException;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.type.LogicalType;

/**
 * Reads the HTTP request of a command. It reads the body bytes itself, because the request hash covers the exact bytes
 * and the size limit must apply before parsing. The JSON rules are stricter than the service default: no unknown or
 * repeated fields, and no silent type conversion.
 */
@Component
class CommandRequestReader {
    private static final int MAX_BODY_BYTES = 256 * 1024;
    private static final String KEY_HEADER = "Idempotency-Key";
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9_-]{16,128}");

    private final JsonMapper json = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .withCoercionConfig(
                    LogicalType.Textual,
                    config -> config.setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                            .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
                            .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail))
            .withCoercionConfig(
                    LogicalType.Integer, config -> config.setCoercion(CoercionInputShape.Float, CoercionAction.Fail))
            .build();

    <T> Command<T> read(HttpServletRequest request, JwtAuthenticationToken authentication, Class<T> bodyType) {
        requireJson(request.getContentType());
        byte[] bytes = readBody(request);
        String key = request.getHeader(KEY_HEADER);
        if (key == null || !KEY.matcher(key).matches()) {
            throw new InvalidRequestException("The idempotency key is missing or malformed");
        }
        CommandRequest command = new CommandRequest(
                TokenIdentity.issuer(authentication),
                TokenIdentity.subject(authentication),
                key,
                RequestHash.of(request.getMethod(), request.getRequestURI(), bytes));
        return new Command<>(command, parse(bytes, bodyType));
    }

    private static void requireJson(@Nullable String contentType) {
        try {
            if (contentType != null && MediaType.APPLICATION_JSON.includes(MediaType.parseMediaType(contentType))) {
                return;
            }
        } catch (InvalidMediaTypeException exception) {
            throw new UnsupportedMediaTypeException();
        }
        throw new UnsupportedMediaTypeException();
    }

    private static byte[] readBody(HttpServletRequest request) {
        try {
            byte[] bytes = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
            if (bytes.length > MAX_BODY_BYTES) {
                throw new RequestTooLargeException();
            }
            return bytes;
        } catch (IOException exception) {
            throw new InvalidRequestException("The request body ended early", exception);
        }
    }

    private <T> T parse(byte[] bytes, Class<T> bodyType) {
        T body;
        try {
            body = json.readValue(bytes, bodyType);
        } catch (JacksonException exception) {
            // No cause: its message repeats the rejected value.
            throw new InvalidRequestException("The request body is not readable");
        }
        if (body == null) {
            throw new InvalidRequestException("The request body is empty");
        }
        return body;
    }

    /** A command and its parsed body. */
    record Command<T>(CommandRequest request, T body) {}
}
