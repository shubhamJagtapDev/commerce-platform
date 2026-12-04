package com.commerce.catalog.domain;

/** The lifecycle state of a product. A discarded product has no row, so it has no state. */
public enum ProductState {
    DRAFT,
    PUBLISHED,
    WITHDRAWN
}
