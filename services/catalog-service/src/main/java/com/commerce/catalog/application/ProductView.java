package com.commerce.catalog.application;

import com.commerce.catalog.domain.Draft;
import com.commerce.catalog.domain.ProductState;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** One product as a maintainer sees it. */
public record ProductView(
        UUID productId,
        ProductState state,
        long version,
        @Nullable Instant firstPublishedAt,
        Draft draft) {}
