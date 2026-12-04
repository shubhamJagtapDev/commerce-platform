package com.commerce.catalog.persistence;

import com.commerce.catalog.domain.ProductState;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** One row of the maintainer product list. {@code name} is the private draft name. */
public record ProductSummary(
        UUID productId,
        long version,
        ProductState state,
        @Nullable String name) {}
