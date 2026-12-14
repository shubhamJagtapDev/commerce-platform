package com.commerce.catalog.application;

import com.commerce.catalog.domain.Draft;
import com.commerce.catalog.domain.ProductState;
import com.commerce.catalog.domain.PublicContent;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** One product as a maintainer sees it. The public content is null before the first publish. */
public record ProductView(
        UUID productId,
        ProductState state,
        long version,
        @Nullable Instant firstPublishedAt,
        Draft draft,
        @Nullable PublicContent publicContent) {}
