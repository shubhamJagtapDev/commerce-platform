package com.commerce.archfixtures.ordering;

import org.springframework.web.bind.annotation.ExceptionHandler;

/** Breaks rule 6. */
class LocalExceptionHandler {
    @ExceptionHandler
    void handle(RuntimeException exception) {}
}
