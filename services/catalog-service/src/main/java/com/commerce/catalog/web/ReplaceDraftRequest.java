package com.commerce.catalog.web;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.Nullable;

record ReplaceDraftRequest(
        @Schema(
                minimum = "0",
                requiredMode = Schema.RequiredMode.REQUIRED,
                description = "The version the maintainer read.")
        @Nullable
        Long expectedVersion,

        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) @Nullable
        DraftRequest draft) {}
