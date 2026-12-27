package com.commerce.stripemock.paymentintent;

import com.commerce.stripemock.stripeapi.StripeException;
import com.commerce.stripemock.stripeapi.StripeForm;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.regex.Pattern;

/** The checked parameters of a create (api.md, section 3.1). */
record CreateCommand(
        long amount,
        String currency,
        CaptureMethod captureMethod,
        boolean redirectsAllowed,
        Map<String, String> metadata) {

    private static final String ENABLED = "automatic_payment_methods[enabled]";
    private static final String REDIRECTS = "automatic_payment_methods[allow_redirects]";
    private static final Set<String> ACCEPTED =
            Set.of("amount", "currency", "capture_method", "confirm", ENABLED, REDIRECTS, StripeForm.METADATA);
    private static final Set<String> NOT_SUPPORTED = Set.of("payment_method", "payment_method_types");
    private static final Pattern CURRENCY = Pattern.compile("[a-z]{3}");

    CreateCommand {
        metadata = Collections.unmodifiableMap(new TreeMap<>(metadata));
    }

    /** The checks run in the order of api.md, section 2.3: the first one that fails is the reply. */
    static CreateCommand from(StripeForm form, long minimumAmount) {
        // 1. Unknown, then not supported.
        form.rejectUnknown(ACCEPTED, NOT_SUPPORTED);
        form.rejectValue("confirm", "true");
        form.rejectValue(ENABLED, "false");
        form.rejectValue("capture_method", "manual");

        // 2. Missing.
        form.requiredText("amount");
        form.requiredText("currency");

        // 3. Bad values.
        long amount = form.requiredInteger("amount");
        String currency = form.requiredText("currency");
        if (!CURRENCY.matcher(currency).matches()) {
            throw StripeException.invalidValue("currency", "Invalid currency: " + currency + ".");
        }
        form.optionalBoolean("confirm");
        form.optionalBoolean(ENABLED);
        CaptureMethod captureMethod = Objects.requireNonNullElse(
                form.optionalChoice("capture_method", Arrays.asList(CaptureMethod.values()), method -> method.value),
                CaptureMethod.AUTOMATIC_ASYNC);
        String redirects = form.optionalChoice(REDIRECTS, List.of("always", "never"), Function.identity());
        Map<String, String> metadata = form.metadata();

        // 4. The minimum amount.
        if (amount < minimumAmount) {
            throw StripeException.amountTooSmall(minimumAmount);
        }
        return new CreateCommand(amount, currency, captureMethod, !"never".equals(redirects), metadata);
    }
}
