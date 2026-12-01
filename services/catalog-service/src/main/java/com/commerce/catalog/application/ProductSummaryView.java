package com.commerce.catalog.application;

import com.commerce.catalog.domain.ProductState;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** One product in a maintainer list. {@code name} is the private draft name. */
public record ProductSummaryView(
        UUID productId,
        long version,
        ProductState state,
        @Nullable String name) {}
