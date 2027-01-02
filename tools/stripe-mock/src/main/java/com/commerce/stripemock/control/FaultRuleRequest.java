package com.commerce.stripemock.control;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.jspecify.annotations.Nullable;

@ActionFitsOperation
record FaultRuleRequest(
        @Schema(description = "The label of one test run.") @NotNull(message = ViolationCode.REQUIRED) @ScenarioLabel
        String scenario,

        @NotNull(message = ViolationCode.REQUIRED) FaultOperation operation,

        @NotNull(message = ViolationCode.REQUIRED) @Valid FaultActionBody action,

        @Schema(description = "How many calls or events use the rule.", defaultValue = "1")
        @Min(value = 1, message = ViolationCode.INVALID)
        @Nullable
        Integer times) {

    int timesOrDefault() {
        return times == null ? 1 : times;
    }
}
