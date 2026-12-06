package com.commerce.catalog.domain;

import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * The public content of a product: the draft fields that a publish copied, and the brand name at that time. Only
 * listed variants are included, in ID order.
 *
 * @param longDescription a JSON object as text, or null
 */
public record PublicContent(
        String name,
        String shortDescription,
        UUID brandId,
        String brandName,
        UUID categoryId,
        List<String> imageUrls,
        @Nullable String longDescription,
        List<String> optionNames,
        List<Draft.Variant> variants) {

    public PublicContent {
        imageUrls = List.copyOf(imageUrls);
        optionNames = List.copyOf(optionNames);
        variants = List.copyOf(variants);
    }
}
