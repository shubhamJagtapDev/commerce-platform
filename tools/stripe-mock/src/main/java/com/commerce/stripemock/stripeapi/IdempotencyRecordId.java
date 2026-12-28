package com.commerce.stripemock.stripeapi;

import java.io.Serializable;
import java.util.Arrays;

/** The two key columns. A record compares an array by reference, so {@code equals} compares the bytes. */
@SuppressWarnings("ArrayRecordComponent") // equals and hashCode below use the bytes.
record IdempotencyRecordId(byte[] apiKeyHash, String idempotencyKey) implements Serializable {
    @Override
    public boolean equals(Object other) {
        return other instanceof IdempotencyRecordId(byte[] keyHash, String key)
                && Arrays.equals(apiKeyHash, keyHash)
                && idempotencyKey.equals(key);
    }

    @Override
    public int hashCode() {
        return 31 * Arrays.hashCode(apiKeyHash) + idempotencyKey.hashCode();
    }
}
