package com.commerce.stripemock.control;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/_control/scenarios/{scenario}")
@Tag(name = "Scenarios", description = "The journal of one scenario label, and housekeeping.")
@ApiResponse(responseCode = "400", description = "The label is not valid.", content = @Content)
@ApiResponse(responseCode = "500", description = "An unexpected error.", content = @Content)
class ScenarioController {

    private final FaultRuleService faultRules;

    private final JournalService journal;

    ScenarioController(FaultRuleService faultRules, JournalService journal) {
        this.faultRules = faultRules;
        this.journal = journal;
    }

    @GetMapping("/journal")
    @Operation(
            summary = "Read what stripe-mock saw for one scenario label",
            description =
                    "The calls and the webhook sends in time order, and the objects of the label as they are now.")
    @ApiResponse(
            responseCode = "200",
            description = "The journal. A label with no calls gives empty lists.",
            useReturnTypeSchema = true)
    JournalReply readJournal(@PathVariable @ScenarioLabel String scenario) {
        return journal.read(scenario);
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(
            summary = "Delete the fault rules of one scenario label",
            description = "The payments, refunds, events and journal of the label stay.")
    @ApiResponse(responseCode = "204", description = "The label has no rules now, also when it had none.")
    void delete(@PathVariable @ScenarioLabel String scenario) {
        faultRules.deleteAll(scenario);
    }
}
