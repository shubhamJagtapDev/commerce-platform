package com.commerce.stripemock.control;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * The {@code action} of a rule, in a request and in a reply. {@link ActionFitsOperation} checks which members must be
 * there. Each message is a {@link ViolationCode}.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(name = "FaultAction", description = "The members depend on the type and on the operation of the rule.")
record FaultActionBody(
        @NotNull(message = ViolationCode.REQUIRED) FaultActionType type,

        @Schema(description = "Only for a delay of a /v1 call, and required there.") @Nullable
        FaultPhase phase,

        @Schema(description = "Wait in milliseconds. Required for a delay.")
        @Min(value = 1, message = ViolationCode.INVALID)
        @Nullable
        Integer millis,

        @Schema(
                description = "Required for an error.",
                allowableValues = {"400", "403", "429", "500"})
        @Nullable
        Integer status,

        @Schema(description = "The Stripe error code. Optional for an error 400 or 403.")
        @Pattern(regexp = "[^\\x00]+", message = ViolationCode.INVALID)
        @Nullable
        String code,

        @Schema(description = "Extra copies. Required for a duplicate.")
        @Min(value = 1, message = ViolationCode.INVALID)
        @Nullable
        Integer count) {

    static FaultActionBody of(FaultAction action) {
        Integer status = action.status() == null ? null : action.status().intValue();
        return new FaultActionBody(
                action.type(), action.phase(), action.millis(), status, action.code(), action.count());
    }

    FaultAction toAction() {
        return new FaultAction(type, phase, millis, status == null ? null : status.shortValue(), code, count);
    }
}
