package com.commerce.catalog.web;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.Nullable;

record CreateProductRequest(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) @Nullable
        DraftRequest draft) {}
