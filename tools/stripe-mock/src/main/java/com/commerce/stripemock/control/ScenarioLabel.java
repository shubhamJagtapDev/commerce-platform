package com.commerce.stripemock.control;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;
import jakarta.validation.ReportAsSingleViolation;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 1 to 500 characters, as {@code fault_rule_scenario_length}. PostgreSQL cannot store the character U+0000. */
@Target({ElementType.FIELD, ElementType.PARAMETER})
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = {})
@ReportAsSingleViolation
@Size(min = 1, max = 500)
@Pattern(regexp = "[^\\x00]*")
@interface ScenarioLabel {

    String message() default ViolationCode.INVALID;

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};
}
