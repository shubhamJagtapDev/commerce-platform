package com.commerce.stripemock.control;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/_control/faults")
@Tag(name = "Faults", description = "Fault rules for one scenario label.")
@ApiResponse(responseCode = "400", description = "The body, the path or the query is not valid.", content = @Content)
@ApiResponse(responseCode = "500", description = "An unexpected error.", content = @Content)
class FaultRuleController {

    private final FaultRuleService faultRules;

    FaultRuleController(FaultRuleService faultRules) {
        this.faultRules = faultRules;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(
            summary = "Add a fault rule for one scenario label",
            description =
                    "A call or an event with this label and operation uses the rule. The oldest rule is used first.")
    @ApiResponse(responseCode = "201", description = "The rule is stored.", useReturnTypeSchema = true)
    FaultRuleReply add(@Valid @RequestBody FaultRuleRequest request) {
        FaultRule rule = faultRules.add(
                request.scenario(), request.operation(), request.action().toAction(), request.timesOrDefault());
        return FaultRuleReply.of(rule);
    }

    @GetMapping
    @Operation(summary = "List the fault rules of one scenario label, the oldest first")
    @ApiResponse(
            responseCode = "200",
            description = "Also the rules that are used up. An unknown label gives an empty list.",
            useReturnTypeSchema = true)
    FaultRuleListReply list(@RequestParam @ScenarioLabel String scenario) {
        return new FaultRuleListReply(
                faultRules.list(scenario).stream().map(FaultRuleReply::of).toList());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Delete one fault rule")
    @ApiResponse(responseCode = "204", description = "The rule is deleted.")
    @ApiResponse(responseCode = "404", description = "No rule has this ID.", content = @Content)
    void delete(@PathVariable UUID id) {
        faultRules.delete(id);
    }
}
