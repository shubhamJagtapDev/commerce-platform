package com.commerce.stripemock.paymentintent;

import com.commerce.stripemock.platform.StripeMockProperties;
import com.commerce.stripemock.stripeapi.Operation;
import com.commerce.stripemock.stripeapi.StripeCall;
import com.commerce.stripemock.stripeapi.StripeCalls;
import com.commerce.stripemock.stripeapi.StripeForm;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Set;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class PaymentIntentController {

    private final StripeMockProperties properties;
    private final StripeCalls calls;
    private final PaymentIntents paymentIntentsRepo;
    private final CreatePaymentIntent createPaymentIntent;
    private final RetrievePaymentIntent retrievePaymentIntent;
    private final ConfirmPaymentIntent confirmPaymentIntent;
    private final CancelPaymentIntent cancelPaymentIntent;

    PaymentIntentController(
            StripeMockProperties properties,
            StripeCalls calls,
            PaymentIntents paymentIntentsRepo,
            CreatePaymentIntent createPaymentIntent,
            RetrievePaymentIntent retrievePaymentIntent,
            ConfirmPaymentIntent confirmPaymentIntent,
            CancelPaymentIntent cancelPaymentIntent) {
        this.properties = properties;
        this.calls = calls;
        this.paymentIntentsRepo = paymentIntentsRepo;
        this.createPaymentIntent = createPaymentIntent;
        this.retrievePaymentIntent = retrievePaymentIntent;
        this.confirmPaymentIntent = confirmPaymentIntent;
        this.cancelPaymentIntent = cancelPaymentIntent;
    }

    @PostMapping("/v1/payment_intents")
    ResponseEntity<String> create(HttpServletRequest request, StripeForm form) {
        var command = CreateCommand.from(form, properties.amount().minimumMinor());
        var call = StripeCall.of(Operation.PAYMENT_INTENT_CREATE, request, form, null, form.scenarioLabel());
        return calls.run(call, () -> createPaymentIntent.run(command));
    }

    @GetMapping("/v1/payment_intents/{id}")
    ResponseEntity<String> retrieve(@PathVariable String id, StripeForm form, HttpServletRequest request) {
        form.rejectUnknown(Set.of(), Set.of());
        var call =
                StripeCall.of(Operation.PAYMENT_INTENT_RETRIEVE, request, form, id, paymentIntentsRepo.findLabel(id));
        return calls.run(call, () -> retrievePaymentIntent.run(id));
    }

    @PostMapping("/v1/payment_intents/{id}/confirm")
    ResponseEntity<String> confirm(@PathVariable String id, HttpServletRequest request, StripeForm form) {
        var command = ConfirmCommand.from(id, form);
        var call = StripeCall.of(Operation.PAYMENT_INTENT_CONFIRM, request, form, id, paymentIntentsRepo.findLabel(id));
        return calls.run(call, () -> confirmPaymentIntent.run(command, call.eventCaller()));
    }

    @PostMapping("/v1/payment_intents/{id}/cancel")
    ResponseEntity<String> cancel(@PathVariable String id, HttpServletRequest request, StripeForm form) {
        var command = CancelCommand.from(id, form);
        var call = StripeCall.of(Operation.PAYMENT_INTENT_CANCEL, request, form, id, paymentIntentsRepo.findLabel(id));
        return calls.run(call, () -> cancelPaymentIntent.run(command, call.eventCaller()));
    }
}
