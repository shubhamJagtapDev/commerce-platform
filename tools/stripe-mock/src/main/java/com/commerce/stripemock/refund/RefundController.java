package com.commerce.stripemock.refund;

import com.commerce.stripemock.paymentintent.PaymentIntents;
import com.commerce.stripemock.stripeapi.Operation;
import com.commerce.stripemock.stripeapi.StripeCall;
import com.commerce.stripemock.stripeapi.StripeCalls;
import com.commerce.stripemock.stripeapi.StripeForm;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1")
class RefundController {
    private final StripeCalls calls;
    private final PaymentIntents paymentIntentsRepo;
    private final Refunds refundsRepo;
    private final CreateRefund createRefund;
    private final RetrieveRefund retrieveRefund;
    private final ListRefunds listRefunds;

    RefundController(
            StripeCalls calls,
            PaymentIntents paymentIntentsRepo,
            Refunds refundsRepo,
            CreateRefund createRefund,
            RetrieveRefund retrieveRefund,
            ListRefunds listRefunds) {
        this.calls = calls;
        this.paymentIntentsRepo = paymentIntentsRepo;
        this.refundsRepo = refundsRepo;
        this.createRefund = createRefund;
        this.retrieveRefund = retrieveRefund;
        this.listRefunds = listRefunds;
    }

    @PostMapping("/refunds")
    ResponseEntity<String> create(HttpServletRequest request, StripeForm form) {
        var command = CreateRefundCommand.from(form);
        var call = StripeCall.of(Operation.REFUND_CREATE, request, form, null, labelOf(command));
        return calls.run(call, () -> createRefund.run(command, call.eventCaller()));
    }

    @GetMapping("/refunds/{id}")
    ResponseEntity<String> retrieve(@PathVariable String id, HttpServletRequest request, StripeForm form) {
        form.rejectUnknown(Set.of(), Set.of());
        var call = StripeCall.of(Operation.REFUND_RETRIEVE, request, form, id, refundsRepo.findLabel(id));
        return calls.run(call, () -> retrieveRefund.run(id));
    }

    @GetMapping("/refunds")
    ResponseEntity<String> list(HttpServletRequest request, StripeForm form) {
        var command = ListRefundsCommand.from(form);
        var call = StripeCall.of(
                Operation.REFUND_LIST,
                request,
                form,
                command.intentId(),
                paymentIntentsRepo.findLabel(command.intentId()));
        return calls.run(call, () -> listRefunds.run(command));
    }

    /** The same rule as in {@link CreateRefund}: an {@code order_id} on the refund is plain metadata. */
    private @Nullable String labelOf(CreateRefundCommand command) {
        String ownLabel = command.metadata().get("scenario");
        return ownLabel == null ? paymentIntentsRepo.findLabel(command.intentId()) : ownLabel;
    }
}
