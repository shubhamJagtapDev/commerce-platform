package com.commerce.stripemock.control;

import java.net.URI;
import java.util.Locale;
import org.springframework.http.HttpStatus;

/** The problems of the control API (api.md, section 6.3). */
enum ProblemCode {
    INVALID_REQUEST(HttpStatus.BAD_REQUEST, "Invalid request"),
    FAULT_RULE_NOT_FOUND(HttpStatus.NOT_FOUND, "Fault rule not found"),
    NOT_FOUND(HttpStatus.NOT_FOUND, "Not found"),
    INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "Internal error");

    final HttpStatus status;
    final String title;

    ProblemCode(HttpStatus status, String title) {
        this.status = status;
        this.title = title;
    }

    URI type() {
        return URI.create(
                "urn:commerce:problem:" + name().toLowerCase(Locale.ROOT).replace('_', '-'));
    }
}
