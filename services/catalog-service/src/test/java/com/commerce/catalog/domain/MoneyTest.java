package com.commerce.catalog.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class MoneyTest {
    @ParameterizedTest
    @CsvSource({"0.01,0.01", "800.00,800.00", "800.5,800.50", "800,800.00", "999999999.99,999999999.99"})
    void validAmountIsKeptExactlyWithTwoDecimals(String text, String stored) {
        assertThat(Money.parseInr(text))
                .hasValueSatisfying(money -> assertThat(money.amount()).hasToString(stored));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                " ",
                "0",
                "0.00",
                "-1.00",
                "+1.00",
                "0.001",
                "800.005",
                "1000000000",
                "999999999.991",
                "1e3",
                "1,000.00",
                "00800.00",
                ".50",
                "800.",
                "NaN",
                "٨٠٠",
                " 800.00"
            })
    void otherAmountIsRejectedAndNeverRounded(String text) {
        assertThat(Money.parseInr(text)).isEmpty();
    }

    @Test
    void currencyIsInr() {
        assertThat(Money.CURRENCY).isEqualTo("INR");
    }
}
