package com.commerce.orderprocessing.shared;

public record Quantity(int value) {
    public Quantity {
        if (value < 1) {
            throw new IllegalArgumentException("A quantity is at least 1");
        }
    }
}
