package com.commerce.stripemock.paymentintent;

import com.commerce.stripemock.platform.StripeMockProperties;
import com.commerce.stripemock.stripeapi.StripeCalls;
import com.commerce.stripemock.stripeapi.StripeForm;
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

    PaymentIntentController(
            StripeMockProperties properties,
            StripeCalls calls,
            CreatePaymentIntent createPaymentIntent,
            RetrievePaymentIntent retrievePaymentIntent) {
        this.properties = properties;
        this.calls = calls;
        this.createPaymentIntent = createPaymentIntent;
        this.retrievePaymentIntent = retrievePaymentIntent;
    }

    @PostMapping("/v1/payment_intents")
    ResponseEntity<String> create(StripeForm form) {
        var command = CreateCommand.from(form, properties.amount().minimumMinor());
        return calls.run(() -> createPaymentIntent.run(command));
    }

    @GetMapping("/v1/payment_intents/{id}")
    ResponseEntity<String> retrieve(@PathVariable String id, StripeForm form) {
        form.rejectUnknown(Set.of(), Set.of());
        return calls.run(() -> retrievePaymentIntent.run(id));
    }
}
