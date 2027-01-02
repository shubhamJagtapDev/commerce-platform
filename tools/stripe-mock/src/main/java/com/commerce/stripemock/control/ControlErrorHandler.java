package com.commerce.stripemock.control;

import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.exc.UnrecognizedPropertyException;

/**
 * RFC 9457 problems for the control API (api.md, section 6.3). It comes before the handler of /v1, which also takes each
 * exception and would answer with the error body of Stripe.
 */
@Slf4j
@RestControllerAdvice(basePackageClasses = ControlErrorHandler.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
class ControlErrorHandler {

    /** The field of a violation that no member of the body caused. */
    private static final String WHOLE_BODY = "body";

    @ExceptionHandler
    ProblemDetail expected(ControlProblemException exception) {
        return problem(exception.code());
    }

    /** The message of each constraint is a {@link ViolationCode}. */
    @ExceptionHandler
    ProblemDetail badBody(MethodArgumentNotValidException exception) {
        return invalid(exception.getFieldErrors().stream()
                .map(error -> new Violation(error.getField(), Objects.requireNonNull(error.getDefaultMessage())))
                .toList());
    }

    /** JSON that does not fit {@link FaultRuleRequest}. Jackson stops at the first member, so there is one violation. */
    @ExceptionHandler
    ProblemDetail unreadableBody(HttpMessageNotReadableException exception) {
        if (!(exception.getCause() instanceof JacksonException cause)
                || cause.getPath().isEmpty()) {
            return invalid(WHOLE_BODY, ViolationCode.INVALID);
        }
        String field = cause.getPath().stream()
                .map(JacksonException.Reference::getPropertyName)
                .collect(Collectors.joining("."));
        return invalid(
                field, cause instanceof UnrecognizedPropertyException ? ViolationCode.UNKNOWN : ViolationCode.INVALID);
    }

    @ExceptionHandler
    ProblemDetail bodyIsNotJson(HttpMediaTypeNotSupportedException exception) {
        return invalid(WHOLE_BODY, ViolationCode.INVALID);
    }

    @ExceptionHandler
    ProblemDetail missingQueryValue(MissingServletRequestParameterException exception) {
        return invalid(exception.getParameterName(), ViolationCode.REQUIRED);
    }

    @ExceptionHandler
    ProblemDetail badPathOrQueryType(MethodArgumentTypeMismatchException exception) {
        return invalid(exception.getName(), ViolationCode.INVALID);
    }

    @ExceptionHandler
    ProblemDetail badPathOrQueryValue(HandlerMethodValidationException exception) {
        return invalid(exception.getParameterValidationResults().stream()
                .map(result ->
                        Objects.requireNonNull(result.getMethodParameter().getParameterName()))
                .map(name -> new Violation(name, ViolationCode.INVALID))
                .toList());
    }

    /** A bug, or the database. The reply shows no detail. */
    @ExceptionHandler
    ProblemDetail unexpected(Exception exception) {
        log.error("A /_control call failed", exception);
        return problem(ProblemCode.INTERNAL_ERROR);
    }

    private static ProblemDetail invalid(String field, String code) {
        return invalid(List.of(new Violation(field, code)));
    }

    private static ProblemDetail invalid(List<Violation> violations) {
        ProblemDetail problem = problem(ProblemCode.INVALID_REQUEST);
        problem.setProperty("violations", violations);
        return problem;
    }

    private static ProblemDetail problem(ProblemCode code) {
        ProblemDetail problem = ProblemDetail.forStatus(code.status);
        problem.setType(code.type());
        problem.setTitle(code.title);
        problem.setProperty("code", code.name());
        return problem;
    }
}
