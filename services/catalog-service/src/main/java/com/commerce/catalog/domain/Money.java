package com.commerce.catalog.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Optional;
import java.util.regex.Pattern;

/** An exact INR amount from 0.01 to 999999999.99 with two decimals. It is never rounded. */
public record Money(BigDecimal amount) {
    public static final String CURRENCY = "INR";

    /** The format sets the upper limit of 999999999.99. */
    private static final Pattern DECIMAL = Pattern.compile("(0|[1-9][0-9]{0,8})(\\.[0-9]{1,2})?");

    /** The amount, or empty when the text is not a valid INR amount. */
    public static Optional<Money> parseInr(String text) {
        if (!DECIMAL.matcher(text).matches()) {
            return Optional.empty();
        }
        BigDecimal amount = new BigDecimal(text).setScale(2, RoundingMode.UNNECESSARY);
        return amount.signum() > 0 ? Optional.of(new Money(amount)) : Optional.empty();
    }
}
