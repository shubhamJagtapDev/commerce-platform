package com.commerce.catalog.domain;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Draft content as the maintainer sent it. Any value can be missing or wrong. {@link DraftRules} turns it into a
 * {@link Draft}.
 *
 * @param longDescription a JSON value as plain Java: Map, List, String, Number, Boolean, or null
 */
public record DraftProposal(
        @Nullable String name,
        @Nullable String shortDescription,
        @Nullable String brandId,
        @Nullable String categoryId,
        List<@Nullable String> imageUrls,
        @Nullable Object longDescription,
        List<@Nullable String> optionNames,
        List<@Nullable Variant> variants) {

    public record Variant(
            @Nullable String variantId,
            List<@Nullable String> optionValues,
            @Nullable Boolean sellable,
            @Nullable Price price) {}

    public record Price(@Nullable String amount, @Nullable String currency) {}
}
