package com.commerce.stripemock.control;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/_control/scenarios/{scenario}")
@Tag(name = "Scenarios", description = "Housekeeping for one scenario label.")
@ApiResponse(responseCode = "400", description = "The label is not valid.", content = @Content)
@ApiResponse(responseCode = "500", description = "An unexpected error.", content = @Content)
class ScenarioController {

    private final FaultRuleService faultRules;

    ScenarioController(FaultRuleService faultRules) {
        this.faultRules = faultRules;
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(
            summary = "Delete the fault rules of one scenario label",
            description = "The payments, refunds and events of the label stay.")
    @ApiResponse(responseCode = "204", description = "The label has no rules now, also when it had none.")
    void delete(@PathVariable @ScenarioLabel String scenario) {
        faultRules.deleteAll(scenario);
    }
}
