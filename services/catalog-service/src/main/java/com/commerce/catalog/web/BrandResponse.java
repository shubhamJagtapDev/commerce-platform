package com.commerce.catalog.web;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

@Schema(description = "A brand that a maintainer can choose.")
record BrandResponse(UUID brandId, String name) {}
