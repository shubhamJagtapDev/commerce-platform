package com.commerce.stripemock.control;

final class FaultRuleNotFoundException extends ControlProblemException {

    FaultRuleNotFoundException() {
        super(ProblemCode.FAULT_RULE_NOT_FOUND);
    }
}
