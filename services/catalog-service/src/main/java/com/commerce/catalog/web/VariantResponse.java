package com.commerce.catalog.web;

import com.commerce.catalog.domain.Money;
import com.commerce.catalog.domain.Variant;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** One variant in the draft or in the public content. */
record VariantResponse(
        UUID variantId,
        List<String> optionValues,
        boolean sellable,
        @Nullable PriceResponse price) {

    static VariantResponse of(Variant variant) {
        Money price = variant.price();
        return new VariantResponse(
                variant.variantId(),
                variant.optionValues(),
                variant.sellable(),
                price == null ? null : new PriceResponse(price.amount().toPlainString(), Money.CURRENCY));
    }

    record PriceResponse(
            @Schema(example = "800.00") String amount,
            @Schema(example = "INR") String currency) {}
}
