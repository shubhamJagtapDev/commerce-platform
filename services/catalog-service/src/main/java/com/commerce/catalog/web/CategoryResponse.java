package com.commerce.catalog.web;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

@Schema(description = "A main category or a subcategory.")
record CategoryResponse(
        UUID categoryId,

        @Schema(description = "Null for a main category.") @Nullable
        UUID parentId,

        String name) {}
