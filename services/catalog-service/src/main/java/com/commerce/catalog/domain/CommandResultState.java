package com.commerce.catalog.domain;

/** The state that a command receipt reports. It is a product state, or DISCARDED for a product that has no row. */
public enum CommandResultState {
    DRAFT,
    PUBLISHED,
    WITHDRAWN,
    DISCARDED;

    public static CommandResultState of(ProductState state) {
        // No default: a new or renamed ProductState constant must fail the build here, not a later request.
        return switch (state) {
            case DRAFT -> DRAFT;
            case PUBLISHED -> PUBLISHED;
            case WITHDRAWN -> WITHDRAWN;
        };
    }
}
