package com.commerce.catalog.web;

import com.commerce.catalog.domain.DraftProposal;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** Draft content in a request. Every value is optional here: the domain reports a missing or wrong value by field. */
@Schema(description = "The complete private draft. It can be incomplete, but a supplied value must be valid.")
record DraftRequest(
        @Schema(maxLength = 200) @Nullable String name,
        @Schema(maxLength = 2000) @Nullable String shortDescription,
        @Schema(format = "uuid") @Nullable String brandId,

        @Schema(
                format = "uuid",
                requiredMode = Schema.RequiredMode.REQUIRED,
                description = "A main category or a subcategory.")
        @Nullable
        String categoryId,

        @Schema(description = "0 to 10 unique HTTPS URLs without credentials or fragment.") @Nullable
        List<@Nullable String> imageUrls,

        @Schema(type = "object", description = "A JSON object of at most 32 KiB as stored.") @Nullable
        Object longDescription,

        @Schema(description = "0 to 2 different names.") @Nullable
        List<@Nullable String> optionNames,

        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "1 to 100 variants.") @Nullable
        List<@Nullable VariantRequest> variants) {

    DraftProposal toProposal() {
        List<DraftProposal.@Nullable Variant> proposedVariants = new ArrayList<>();
        for (VariantRequest variant : orEmpty(variants)) {
            proposedVariants.add(variant == null ? null : variant.toProposal());
        }
        return new DraftProposal(
                name,
                shortDescription,
                brandId,
                categoryId,
                orEmpty(imageUrls),
                longDescription,
                orEmpty(optionNames),
                proposedVariants);
    }

    private static <T extends @Nullable Object> List<T> orEmpty(@Nullable List<T> values) {
        return values == null ? List.of() : values;
    }

    record VariantRequest(
            @Schema(format = "uuid", requiredMode = Schema.RequiredMode.REQUIRED) @Nullable
            String variantId,

            @Schema(description = "One value for each option name.") @Nullable
            List<@Nullable String> optionValues,

            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) @Nullable
            Boolean sellable,

            @Nullable PriceRequest price) {

        DraftProposal.Variant toProposal() {
            return new DraftProposal.Variant(
                    variantId,
                    orEmpty(optionValues),
                    sellable,
                    price == null ? null : new DraftProposal.Price(price.amount(), price.currency()));
        }
    }

    record PriceRequest(
            @Schema(example = "800.00", requiredMode = Schema.RequiredMode.REQUIRED) @Nullable
            String amount,

            @Schema(example = "INR", requiredMode = Schema.RequiredMode.REQUIRED) @Nullable
            String currency) {}
}
