package com.commerce.stripemock.control;

/** The control API has no such path, or the path does not have this method. */
final class ControlPathNotFoundException extends ControlProblemException {

    ControlPathNotFoundException() {
        super(ProblemCode.NOT_FOUND);
    }
}
