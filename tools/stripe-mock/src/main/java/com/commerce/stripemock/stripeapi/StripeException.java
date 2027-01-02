package com.commerce.stripemock.stripeapi;

import org.jspecify.annotations.Nullable;

/**
 * A status and a Stripe error. A use case throws it to undo its transaction, or gives it to {@link StripeReplies#of} to
 * commit and save it. Each factory is a row of the error catalogue (api.md, section 2.6), so this class holds the error
 * texts of stripe-mock. Only the text of a decline comes from the caller.
 */
public class StripeException extends RuntimeException {

    private final int statusCode;
    private final StripeError error;

    private StripeException(int statusCode, StripeError error) {
        super(error.message());
        this.statusCode = statusCode;
        this.error = error;
    }

    public static StripeException missingParameter(String name) {
        return badRequest("parameter_missing", name, "Missing required param: " + name + ".");
    }

    public static StripeException unknownParameter(String name) {
        return badRequest("parameter_unknown", name, "Received unknown parameter: " + name);
    }

    public static StripeException invalidInteger(String name, String value) {
        return badRequest("parameter_invalid_integer", name, "Invalid integer: " + value);
    }

    /** A bad value that Stripe gives no code. */
    public static StripeException invalidValue(String param, String message) {
        return badRequest(null, param, message);
    }

    /** For a feature that Stripe has and stripe-mock does not (api.md, A2). */
    public static StripeException notSupported(String name, String value) {
        return invalidValue(
                name,
                "stripe-mock does not support " + name + "=" + value
                        + ". See docs/architecture/order-processing/stripe-mock/api.md.");
    }

    public static StripeException amountTooSmall(long minimum) {
        return badRequest("amount_too_small", "amount", "Amount must be at least " + minimum + " minor units.");
    }

    public static StripeException invalidRequestBody() {
        return badRequest(null, null, "Invalid request body.");
    }

    public static StripeException missingApiKey() {
        return invalidRequest(401, null, null, "You did not provide an API key.");
    }

    /** Only the last characters of the key that the caller sent. */
    public static StripeException invalidApiKey(String lastCharacters) {
        return invalidRequest(401, null, null, "Invalid API Key provided: sk_test_****" + lastCharacters);
    }

    public static StripeException unknownUrl(String method, String path) {
        return invalidRequest(404, null, null, "Unrecognized request URL (" + method + ": " + path + ").");
    }

    public static StripeException noSuchIntent(String id, String param) {
        return invalidRequest(404, "resource_missing", param, "No such payment_intent: '" + id + "'");
    }

    public static StripeException internalError() {
        return new StripeException(500, new StripeError("api_error", null, null, "An unknown error occurred."));
    }

    /** Stripe's own text (api.md, section 2.6). */
    public static StripeException keyTooLong(int length) {
        return new StripeException(
                400,
                new StripeError(
                        "idempotency_error",
                        null,
                        null,
                        "Idempotent key length is " + length
                                + " characters long, which is outside accepted lengths. Idempotent Keys must be 1-255 characters long."));
    }

    /** The idempotency key was first used with another body. */
    public static StripeException anotherBody() {
        return new StripeException(
                400,
                new StripeError(
                        "idempotency_error",
                        null,
                        null,
                        "Keys for idempotent requests can only be used with the same parameters they were first used with."));
    }

    /** The first call with this idempotency key still runs. The client may try again. */
    public static StripeException keyInUse(String key) {
        return new StripeException(
                409,
                new StripeError(
                        "idempotency_error",
                        "idempotency_key_in_use",
                        null,
                        "There is currently another in-progress request using this Idempotent Key " + key));
    }

    /** {@code paymentIntent} is the reply object. This package must not know its class (lld.md, section 2.2). */
    public static StripeException noSuchPaymentMethod(String paymentMethod, Object paymentIntent) {
        return badRequestWithIntent(
                "resource_missing", "payment_method", "No such PaymentMethod: '" + paymentMethod + "'", paymentIntent);
    }

    /** {@code action} is the verb of the message, such as {@code confirm}. */
    public static StripeException unexpectedState(String action, String paymentIntentStatus, Object paymentIntent) {
        return badRequestWithIntent(
                "payment_intent_unexpected_state",
                null,
                "You cannot " + action + " this PaymentIntent because it has a status of " + paymentIntentStatus + ".",
                paymentIntent);
    }

    public static StripeException returnUrlRequired() {
        return badRequest(
                null,
                null,
                "This PaymentIntent requires a return_url because it allows redirect-based payment methods. "
                        + "Pass return_url, or create the PaymentIntent with "
                        + "automatic_payment_methods[allow_redirects]=never.");
    }

    /** The use case must return this reply and not throw it: a decline has a failed charge and an event to keep. */
    public static StripeException cardDeclined(String declineCode, String message, Object paymentIntent) {
        return new StripeException(
                402, new StripeError("card_error", "card_declined", declineCode, null, message, paymentIntent));
    }

    public static StripeException integerTooSmall(String name, long minimum) {
        return badRequest(
                "parameter_invalid_integer", name, "This value must be greater than or equal to " + minimum + ".");
    }

    public static StripeException integerTooLarge(String name, long maximum) {
        return badRequest(
                "parameter_invalid_integer", name, "This value must be less than or equal to " + maximum + ".");
    }

    public static StripeException noSuchRefund(String id) {
        return invalidRequest(404, "resource_missing", "id", "No such refund: '" + id + "'");
    }

    /** The use case must throw this one: the same key must work after the payment. */
    public static StripeException noChargeToRefund(String intentId) {
        return badRequest(
                null, null, "This PaymentIntent (" + intentId + ") does not have a successful charge to refund.");
    }

    /** The use case must return this one and the two below: they are saved for the key. */
    public static StripeException earlierRefundFailed(String chargeId) {
        return badRequest(null, null, "A previous attempt to refund charge " + chargeId + " failed.");
    }

    public static StripeException chargeAlreadyRefunded(String chargeId) {
        return badRequest("charge_already_refunded", null, "Charge " + chargeId + " has already been refunded.");
    }

    public static StripeException refundTooLarge(long amount, long left, String currency) {
        return badRequest(
                null,
                "amount",
                "Refund amount (" + amount + " " + currency + ") is greater than unrefunded amount on charge (" + left
                        + " " + currency + ")");
    }

    /**
     * The error of a fault rule. {@code code} is for a {@code 400} or a {@code 403}: the other two never have one.
     */
    public static StripeException fault(int status, @Nullable String code) {
        return switch (status) {
            case 400, 403 -> invalidRequest(status, code, null, "Fault injected by stripe-mock.");
            case 429 ->
                new StripeException(
                        429,
                        new StripeError(
                                "rate_limit_error", null, null, "Too many requests (fault injected by stripe-mock)."));
            case 500 ->
                new StripeException(
                        500,
                        new StripeError(
                                "api_error", null, null, "An unknown error occurred (fault injected by stripe-mock)."));
            default -> throw new IllegalArgumentException("No fault has the status " + status);
        };
    }

    int statusCode() {
        return statusCode;
    }

    StripeError error() {
        return error;
    }

    private static StripeException badRequest(@Nullable String code, @Nullable String param, String message) {
        return invalidRequest(400, code, param, message);
    }

    private static StripeException badRequestWithIntent(
            String code, @Nullable String param, String message, Object paymentIntent) {
        return new StripeException(
                400, new StripeError("invalid_request_error", code, null, param, message, paymentIntent));
    }

    private static StripeException invalidRequest(
            int status, @Nullable String code, @Nullable String param, String message) {
        return new StripeException(status, new StripeError("invalid_request_error", code, param, message));
    }
}
