package com.commerce.orderprocessing.shared;

import java.util.Currency;
import java.util.Objects;

/** An amount in the minor unit of its currency, for example cents. */
public record Money(long amountMinor, Currency currency) {

    public Money {
        Objects.requireNonNull(currency, "currency");
        if (amountMinor < 0) {
            throw new IllegalArgumentException("An amount is not negative");
        }
    }

    public Money plus(Money other) {
        if (!currency.equals(other.currency)) {
            throw new IllegalArgumentException("Cannot add " + other.currency + " to " + currency);
        }
        return new Money(Math.addExact(amountMinor, other.amountMinor), currency);
    }

    public Money times(Quantity quantity) {
        return new Money(Math.multiplyExact(amountMinor, quantity.value()), currency);
    }
}
