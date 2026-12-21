package com.commerce.orderprocessing.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Currency;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The rules come from the table in lld.md, section 3. */
@SuppressWarnings("NullAway") // Some tests pass null to prove that it is refused.
class SharedTypesTest {

    private static final Currency INR = Currency.getInstance("INR");
    private static final Currency USD = Currency.getInstance("USD");

    @Test
    void idsRefuseNull() {
        assertThatThrownBy(() -> new OrderId(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new CustomerId(null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void anOrderNumberOfTheAgreedFormIsAccepted() {
        assertThat(new OrderNumber("ORD-2612-7K3M9Q").value()).isEqualTo("ORD-2612-7K3M9Q");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "ORD-2612-7K3M9",
                "ORD-2612-7K3M9QX",
                "ORD-261-7K3M9Q",
                "ord-2612-7K3M9Q",
                "ORD-2612-7k3m9q",
                "ORD-2612-7K3M9I",
                "ORD-2612-7K3M9L",
                "ORD-2612-7K3M9O",
                "ORD-2612-7K3M9U",
                " ORD-2612-7K3M9Q"
            })
    void anOrderNumberOfAnyOtherFormIsRefused(String value) {
        assertThatThrownBy(() -> new OrderNumber(value)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aSkuHasAtMost64Characters() {
        assertThat(new Sku("A".repeat(64)).value()).hasSize(64);
        assertThatThrownBy(() -> new Sku("A".repeat(65))).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    void aBlankSkuIsRefused(String value) {
        assertThatThrownBy(() -> new Sku(value)).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void aQuantityBelowOneIsRefused(int value) {
        assertThatThrownBy(() -> new Quantity(value)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anAmountOfZeroIsAcceptedAndANegativeAmountIsRefused() {
        assertThat(new Money(0, INR).amountMinor()).isZero();
        assertThatThrownBy(() -> new Money(-1, INR)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void moneyAddsAmountsOfOneCurrencyAndMultipliesByAQuantity() {
        assertThat(new Money(1999, INR).plus(new Money(1, INR))).isEqualTo(new Money(2000, INR));
        assertThat(new Money(1999, INR).times(new Quantity(3))).isEqualTo(new Money(5997, INR));
    }

    @Test
    void moneyRefusesToAddAnotherCurrency() {
        assertThatThrownBy(() -> new Money(1, INR).plus(new Money(1, USD)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void moneyRefusesAnOverflow() {
        Money largest = new Money(Long.MAX_VALUE, INR);

        assertThatThrownBy(() -> largest.plus(new Money(1, INR))).isInstanceOf(ArithmeticException.class);
        assertThatThrownBy(() -> largest.times(new Quantity(2))).isInstanceOf(ArithmeticException.class);
    }
}
