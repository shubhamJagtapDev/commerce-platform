package com.commerce.catalog.domain;

import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** One variant of a product. Draft content and public content both use it. */
public record Variant(
        UUID variantId,
        List<String> optionValues,
        boolean sellable,
        @Nullable Money price) {
    public Variant {
        optionValues = List.copyOf(optionValues);
    }
}
