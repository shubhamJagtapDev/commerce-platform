package com.commerce.catalog.config;

import com.commerce.catalog.problem.CatalogProblemException;
import com.commerce.catalog.problem.ProblemCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * The single place that turns an expected Catalog failure into an RFC 9457 response. Framework errors, such as a
 * malformed body, keep Spring's own problem handling. Any other exception stays a 500.
 */
@RestControllerAdvice
public class GlobalProblemHandler {
    private static final Logger LOGGER = LoggerFactory.getLogger(GlobalProblemHandler.class);

    @ExceptionHandler(CatalogProblemException.class)
    ProblemDetail catalogProblem(CatalogProblemException exception) {
        ProblemCode code = exception.code();
        if (code.status().is5xxServerError()) {
            LOGGER.warn("Catalog request failed with code={}", code, exception);
        } else {
            LOGGER.info("Catalog request rejected with code={}", code);
        }
        ProblemDetail problem = ProblemDetail.forStatus(code.status());
        problem.setType(code.type());
        problem.setTitle(code.title());
        problem.setProperty("code", code.name());
        if (!exception.violations().isEmpty()) {
            problem.setProperty("violations", exception.violations());
        }
        return problem;
    }
}
