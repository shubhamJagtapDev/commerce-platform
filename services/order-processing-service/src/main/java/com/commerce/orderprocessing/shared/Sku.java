package com.commerce.orderprocessing.shared;

import java.util.Objects;

public record Sku(String value) {

    private static final int MAX_LENGTH = 64;

    public Sku {
        Objects.requireNonNull(value, "value");
        // PostgreSQL varchar(64) counts code points, so this check does too.
        if (value.isBlank() || value.codePointCount(0, value.length()) > MAX_LENGTH) {
            throw new IllegalArgumentException("A SKU has 1 to 64 characters and is not blank");
        }
    }
}
