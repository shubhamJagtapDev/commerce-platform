package com.commerce.catalog.web;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

@Schema(description = "One page of a list ordered by ID.")
record ListPageResponse<T>(
        List<T> items,
        boolean hasMore,

        @Schema(description = "The last ID of this page. Null on the last page.") @Nullable
        UUID nextAfter) {}
