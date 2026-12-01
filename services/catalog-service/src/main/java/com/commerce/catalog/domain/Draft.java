package com.commerce.catalog.domain;

import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Private draft content that obeys every draft rule. It can be incomplete.
 *
 * @param longDescription a JSON object as text
 */
public record Draft(
        @Nullable String name,
        @Nullable String shortDescription,
        @Nullable UUID brandId,
        UUID categoryId,
        List<String> imageUrls,
        @Nullable String longDescription,
        List<String> optionNames,
        List<Variant> variants) {

    public Draft {
        imageUrls = List.copyOf(imageUrls);
        optionNames = List.copyOf(optionNames);
        variants = List.copyOf(variants);
    }

    public record Variant(
            UUID variantId,
            List<String> optionValues,
            boolean sellable,
            @Nullable Money price) {
        public Variant {
            optionValues = List.copyOf(optionValues);
        }
    }
}
