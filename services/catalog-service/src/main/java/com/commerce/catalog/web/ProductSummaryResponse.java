package com.commerce.catalog.web;

import com.commerce.catalog.domain.ProductState;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

@Schema(description = "One product in a list.")
record ProductSummaryResponse(
        UUID productId,
        long version,
        ProductState state,

        @Schema(description = "The private draft name.") @Nullable
        String name) {}
