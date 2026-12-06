package com.commerce.catalog.web;

import com.commerce.catalog.domain.PublicContent;
import com.fasterxml.jackson.annotation.JsonRawValue;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

@Schema(description = "The public content: the draft fields at the last publish, the brand name, and listed variants.")
record PublicResponse(
        String name,
        String shortDescription,
        UUID brandId,
        String brandName,
        UUID categoryId,
        List<String> imageUrls,
        @Schema(type = "object") @JsonRawValue @Nullable String longDescription,
        List<String> optionNames,

        @Schema(description = "Listed variants in variant ID order.")
        List<DraftResponse.VariantResponse> variants) {

    static PublicResponse of(PublicContent content) {
        return new PublicResponse(
                content.name(),
                content.shortDescription(),
                content.brandId(),
                content.brandName(),
                content.categoryId(),
                content.imageUrls(),
                content.longDescription(),
                content.optionNames(),
                content.variants().stream()
                        .map(DraftResponse.VariantResponse::of)
                        .toList());
    }
}
