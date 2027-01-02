package com.commerce.stripemock.control;

/** An expected failure of the control API. {@link ControlErrorHandler} makes the reply. */
abstract class ControlProblemException extends RuntimeException {

    private final ProblemCode code;

    ControlProblemException(ProblemCode code) {
        super(code.title);
        this.code = code;
    }

    ProblemCode code() {
        return code;
    }
}
