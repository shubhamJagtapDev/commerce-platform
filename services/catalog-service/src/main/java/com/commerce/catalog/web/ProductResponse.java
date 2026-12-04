package com.commerce.catalog.web;

import com.commerce.catalog.application.ProductView;
import com.commerce.catalog.domain.ProductState;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

@Schema(description = "One product with its private draft and its public content.")
record ProductResponse(
        UUID productId,
        ProductState state,
        long version,
        @Nullable Instant firstPublishedAt,
        DraftResponse draft,

        @Schema(description = "Null before the first publish.") @JsonProperty("public") @Nullable
        DraftResponse publicContent) {

    /** Publish does not exist yet, so no product has public content. */
    static ProductResponse of(ProductView product) {
        return new ProductResponse(
                product.productId(),
                product.state(),
                product.version(),
                product.firstPublishedAt(),
                DraftResponse.of(product.draft()),
                null);
    }
}
