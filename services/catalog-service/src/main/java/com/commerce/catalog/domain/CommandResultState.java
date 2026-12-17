package com.commerce.catalog.domain;

/** The state that a command receipt reports. It is a product state, or DISCARDED for a product that has no row. */
public enum CommandResultState {
    DRAFT,
    PUBLISHED,
    WITHDRAWN,
    DISCARDED;

    public static CommandResultState of(ProductState state) {
        return valueOf(state.name());
    }
}
