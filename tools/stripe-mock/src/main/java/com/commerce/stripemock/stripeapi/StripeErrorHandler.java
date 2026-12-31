package com.commerce.stripemock.stripeapi;

import jakarta.servlet.http.HttpServletRequest;
import org.apache.tomcat.util.http.InvalidParameterException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@RestControllerAdvice
class StripeErrorHandler {
    private static final Logger log = LoggerFactory.getLogger(StripeErrorHandler.class);

    private final StripeReplies replies;

    StripeErrorHandler(StripeReplies replies) {
        this.replies = replies;
    }

    @ExceptionHandler(StripeException.class)
    ResponseEntity<String> refused(StripeException exception) {
        return replies.toResponse(replies.of(exception));
    }

    /** A bug, or the database. The reply shows no detail. */
    @ExceptionHandler(Exception.class)
    ResponseEntity<String> unexpected(Exception exception) {
        log.error("A /v1 call failed", exception);
        return refused(StripeException.internalError());
    }

    @ExceptionHandler({NoResourceFoundException.class, HttpRequestMethodNotSupportedException.class})
    ResponseEntity<String> unknownUrl(HttpServletRequest request) {
        return refused(StripeException.unknownUrl(request.getMethod(), request.getRequestURI()));
    }

    /** Tomcat: a broken % code, more than 1000 parameters, or a form over 2 MB. */
    @ExceptionHandler(InvalidParameterException.class)
    ResponseEntity<String> brokenRequestBody() {
        return refused(StripeException.invalidRequestBody());
    }
}
