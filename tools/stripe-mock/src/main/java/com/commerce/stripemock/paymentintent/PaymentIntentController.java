package com.commerce.stripemock.paymentintent;

import com.commerce.stripemock.platform.StripeMockProperties;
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
    private final CreatePaymentIntent createPaymentIntent;
    private final RetrievePaymentIntent retrievePaymentIntent;
    private final ConfirmPaymentIntent confirmPaymentIntent;

    PaymentIntentController(
            StripeMockProperties properties,
            StripeCalls calls,
            CreatePaymentIntent createPaymentIntent,
            RetrievePaymentIntent retrievePaymentIntent,
            ConfirmPaymentIntent confirmPaymentIntent) {
        this.properties = properties;
        this.calls = calls;
        this.createPaymentIntent = createPaymentIntent;
        this.retrievePaymentIntent = retrievePaymentIntent;
        this.confirmPaymentIntent = confirmPaymentIntent;
    }

    @PostMapping("/v1/payment_intents")
    ResponseEntity<String> create(HttpServletRequest request, StripeForm form) {
        var command = CreateCommand.from(form, properties.amount().minimumMinor());
        var call = StripeCall.of(request, form);
        return calls.run(call, () -> createPaymentIntent.run(command));
    }

    @GetMapping("/v1/payment_intents/{id}")
    ResponseEntity<String> retrieve(@PathVariable String id, StripeForm form, HttpServletRequest request) {
        form.rejectUnknown(Set.of(), Set.of());
        var call = StripeCall.of(request, form);
        return calls.run(call, () -> retrievePaymentIntent.run(id));
    }

    @PostMapping("/v1/payment_intents/{id}/confirm")
    ResponseEntity<String> confirm(@PathVariable String id, HttpServletRequest request, StripeForm form) {
        var command = ConfirmCommand.from(id, form);
        var call = StripeCall.of(request, form);
        return calls.run(call, () -> confirmPaymentIntent.run(command, call.eventCaller()));
    }
}
