package com.commerce.stripemock.paymentintent;

import java.util.Arrays;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/** The test payment methods of api.md, section 4. */
enum TestCard {
    VISA("pm_card_visa", ConfirmResult.SUCCEEDS),
    REFUND_FAIL("pm_card_refundFail", RefundBehavior.FAILS_LATER),
    PENDING_REFUND("pm_card_pendingRefund", RefundBehavior.SETTLES_LATER),
    CHARGE_DECLINED("pm_card_chargeDeclined", DeclineCode.GENERIC_DECLINE),
    VISA_CHARGE_DECLINED("pm_card_visa_chargeDeclined", DeclineCode.GENERIC_DECLINE),
    VISA_INSUFFICIENT_FUNDS("pm_card_visa_chargeDeclinedInsufficientFunds", DeclineCode.INSUFFICIENT_FUNDS),
    AUTHENTICATION_REQUIRED("pm_card_authenticationRequired", ConfirmResult.REQUIRES_ACTION);

    private final String paymentMethod;
    private final ConfirmResult confirmResult;
    private final @Nullable DeclineCode declineCode;
    private final RefundBehavior refundBehavior;

    private static final Map<String, TestCard> BY_PAYMENT_METHOD =
            Arrays.stream(values()).collect(Collectors.toUnmodifiableMap(TestCard::paymentMethod, Function.identity()));

    /** For a card that does not decline. */
    TestCard(String paymentMethod, ConfirmResult confirmResult) {
        this(paymentMethod, confirmResult, null, RefundBehavior.AT_ONCE);
    }

    /** For a card that pays, and whose refund changes later. */
    TestCard(String paymentMethod, RefundBehavior refundBehavior) {
        this(paymentMethod, ConfirmResult.SUCCEEDS, null, refundBehavior);
    }

    /** For a card that declines: it always has a reason. */
    TestCard(String paymentMethod, DeclineCode declineCode) {
        this(paymentMethod, ConfirmResult.DECLINES, declineCode, RefundBehavior.AT_ONCE);
    }

    TestCard(
            String paymentMethod,
            ConfirmResult confirmResult,
            @Nullable DeclineCode declineCode,
            RefundBehavior refundBehavior) {
        this.paymentMethod = paymentMethod;
        this.confirmResult = confirmResult;
        this.declineCode = declineCode;
        this.refundBehavior = refundBehavior;
    }

    public String paymentMethod() {
        return paymentMethod;
    }

    ConfirmResult confirmResult() {
        return confirmResult;
    }

    RefundBehavior refundBehavior() {
        return refundBehavior;
    }

    /** Only for a card that {@link ConfirmResult#DECLINES}. */
    DeclineCode declineCode() {
        return Objects.requireNonNull(declineCode, "This card does not decline");
    }

    public static Optional<TestCard> find(String paymentMethod) {
        return Optional.ofNullable(BY_PAYMENT_METHOD.get(paymentMethod));
    }
}
