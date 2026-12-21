package com.commerce.orderprocessing.shared;

import java.util.Objects;
import java.util.regex.Pattern;

/** The short code a customer uses for an order: {@code ORD-YYMM-XXXXXX}, with a Crockford Base32 tail. */
public record OrderNumber(String value) {

    private static final Pattern FORMAT = Pattern.compile("ORD-[0-9]{4}-[0-9A-HJKMNP-TV-Z]{6}");

    public OrderNumber {
        Objects.requireNonNull(value, "value");
        if (!FORMAT.matcher(value).matches()) {
            throw new IllegalArgumentException("An order number has the form ORD-YYMM-XXXXXX");
        }
    }
}
