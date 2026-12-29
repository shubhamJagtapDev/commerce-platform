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
    CHARGE_DECLINED("pm_card_chargeDeclined", DeclineCode.GENERIC_DECLINE),
    VISA_CHARGE_DECLINED("pm_card_visa_chargeDeclined", DeclineCode.GENERIC_DECLINE),
    VISA_INSUFFICIENT_FUNDS("pm_card_visa_chargeDeclinedInsufficientFunds", DeclineCode.INSUFFICIENT_FUNDS),
    AUTHENTICATION_REQUIRED("pm_card_authenticationRequired", ConfirmResult.REQUIRES_ACTION);

    private final String paymentMethod;
    private final ConfirmResult confirmResult;
    private final @Nullable DeclineCode declineCode;

    private static final Map<String, TestCard> BY_PAYMENT_METHOD =
            Arrays.stream(values()).collect(Collectors.toUnmodifiableMap(TestCard::paymentMethod, Function.identity()));

    /** For a card that does not decline. */
    TestCard(String paymentMethod, ConfirmResult confirmResult) {
        this(paymentMethod, confirmResult, null);
    }

    /** For a card that declines: it always has a reason. */
    TestCard(String paymentMethod, DeclineCode declineCode) {
        this(paymentMethod, ConfirmResult.DECLINES, declineCode);
    }

    TestCard(String paymentMethod, ConfirmResult confirmResult, @Nullable DeclineCode declineCode) {
        this.paymentMethod = paymentMethod;
        this.confirmResult = confirmResult;
        this.declineCode = declineCode;
    }

    public String paymentMethod() {
        return paymentMethod;
    }

    ConfirmResult confirmResult() {
        return confirmResult;
    }

    /** Only for a card that {@link ConfirmResult#DECLINES}. */
    DeclineCode declineCode() {
        return Objects.requireNonNull(declineCode, "This card does not decline");
    }

    public static Optional<TestCard> find(String paymentMethod) {
        return Optional.ofNullable(BY_PAYMENT_METHOD.get(paymentMethod));
    }
}
