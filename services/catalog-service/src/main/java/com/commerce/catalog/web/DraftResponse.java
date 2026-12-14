package com.commerce.catalog.web;

import com.commerce.catalog.domain.Draft;
import com.fasterxml.jackson.annotation.JsonRawValue;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

@Schema(description = "The private draft: what the next publish would use.")
record DraftResponse(
        @Nullable String name,
        @Nullable String shortDescription,
        @Nullable UUID brandId,
        UUID categoryId,
        List<String> imageUrls,
        @Schema(type = "object") @JsonRawValue @Nullable String longDescription,
        List<String> optionNames,

        @Schema(description = "In variant ID order.") List<VariantResponse> variants) {

    static DraftResponse of(Draft draft) {
        return new DraftResponse(
                draft.name(),
                draft.shortDescription(),
                draft.brandId(),
                draft.categoryId(),
                draft.imageUrls(),
                draft.longDescription(),
                draft.optionNames(),
                draft.variants().stream().map(VariantResponse::of).toList());
    }
}
