package com.commerce.catalog.web;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.Nullable;

/** The body of a command that sends only the version the maintainer read, such as publish or withdraw variant. */
record ExpectedVersionRequest(
        @Schema(
                minimum = "0",
                requiredMode = Schema.RequiredMode.REQUIRED,
                description = "The version the maintainer read.")
        @Nullable
        Long expectedVersion) {}
