package com.commerce.stripemock.control;

import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * The action has the members of its type, and no others (api.md, section 6.2). The constraint
 * {@code fault_rule_action_shape} of the table has the same rules.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = ActionFitsOperation.Validator.class)
@interface ActionFitsOperation {

    String message() default ViolationCode.INVALID;

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};

    class Validator implements ConstraintValidator<ActionFitsOperation, FaultRuleRequest> {

        private static final Set<Integer> STATUSES = Set.of(400, 403, 429, 500);
        private static final Set<Integer> STATUSES_WITHOUT_CODE = Set.of(429, 500);

        /** A missing operation or type has its own violation, and then nothing more can be said. */
        @Override
        public boolean isValid(FaultRuleRequest request, ConstraintValidatorContext context) {
            @Nullable FaultOperation operation = request.operation();
            @Nullable FaultActionBody action = request.action();
            if (operation == null || action == null || action.type() == null) {
                return true;
            }
            var members = new Members(context);
            FaultActionType type = action.type();
            if (!type.isAllowedFor(operation)) {
                members.refuse("type", ViolationCode.NOT_ALLOWED);
                return members.valid;
            }
            boolean delay = type == FaultActionType.DELAY;
            boolean error = type == FaultActionType.ERROR;
            members.check("phase", action.phase(), delay && !operation.isWebhook());
            members.check("millis", action.millis(), delay);
            members.check("status", action.status(), error);
            members.check("count", action.count(), type == FaultActionType.DUPLICATE);

            Integer status = action.status();
            if (error && status != null && !STATUSES.contains(status)) {
                members.refuse("status", ViolationCode.INVALID);
            }
            boolean codeAllowed = error && (status == null || !STATUSES_WITHOUT_CODE.contains(status));
            if (action.code() != null && !codeAllowed) {
                members.refuse("code", ViolationCode.NOT_ALLOWED);
            }
            return members.valid;
        }
    }

    /** Collects the violations, so that one reply names all of them. */
    class Members {

        private final ConstraintValidatorContext context;
        private boolean valid = true;

        private Members(ConstraintValidatorContext context) {
            this.context = context;
            context.disableDefaultConstraintViolation();
        }

        private void check(String member, @Nullable Object value, boolean needed) {
            if (needed && value == null) {
                refuse(member, ViolationCode.REQUIRED);
            } else if (!needed && value != null) {
                refuse(member, ViolationCode.NOT_ALLOWED);
            }
        }

        private void refuse(String member, String code) {
            valid = false;
            context.buildConstraintViolationWithTemplate(code)
                    .addPropertyNode("action")
                    .addPropertyNode(member)
                    .addConstraintViolation();
        }
    }
}
