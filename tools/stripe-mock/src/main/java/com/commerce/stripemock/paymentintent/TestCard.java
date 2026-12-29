package com.commerce.stripemock.paymentintent;

import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

enum TestCard {
    VISA("pm_card_visa");

    private final String paymentMethod;

    private static final Map<String, TestCard> BY_PAYMENT_METHOD =
            Arrays.stream(values()).collect(Collectors.toUnmodifiableMap(TestCard::paymentMethod, Function.identity()));

    TestCard(String paymentMethod) {
        this.paymentMethod = paymentMethod;
    }

    public String paymentMethod() {
        return paymentMethod;
    }

    public static Optional<TestCard> find(String paymentMethod) {
        return Optional.ofNullable(BY_PAYMENT_METHOD.get(paymentMethod));
    }
}
