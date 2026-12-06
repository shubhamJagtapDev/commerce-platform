package com.commerce.catalog.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class PublishPolicyTest {
    private static final Money PRICE = new Money(new BigDecimal("10.00"));

    @Test
    void completeDraftHasNothingMissing() {
        assertThat(PublishPolicy.missingParts(draft("A", "B", UUID.randomUUID(), variant(true, PRICE))))
                .isEmpty();
    }

    @Test
    void imagesAndLongDescriptionAreOptional() {
        Draft draft = new Draft(
                "A",
                "B",
                UUID.randomUUID(),
                UUID.randomUUID(),
                List.of(),
                null,
                List.of(),
                List.of(variant(true, PRICE)));

        assertThat(PublishPolicy.missingParts(draft)).isEmpty();
    }

    @Test
    void everyMissingPartIsReported() {
        assertThat(PublishPolicy.missingParts(draft(null, null, null, variant(true, null))))
                .containsExactly(
                        new Violation("name", ViolationCode.REQUIRED),
                        new Violation("shortDescription", ViolationCode.REQUIRED),
                        new Violation("brandId", ViolationCode.REQUIRED),
                        new Violation("variants[0].price.amount", ViolationCode.REQUIRED));
    }

    @Test
    void draftWithoutASellableVariantIsIncomplete() {
        assertThat(PublishPolicy.missingParts(draft("A", "B", UUID.randomUUID(), variant(false, null))))
                .containsExactly(new Violation("variants", ViolationCode.REQUIRED));
    }

    @Test
    void unsellableVariantNeedsNoPrice() {
        assertThat(PublishPolicy.missingParts(
                        draft("A", "B", UUID.randomUUID(), variant(false, null), variant(true, PRICE))))
                .isEmpty();
    }

    private static Draft draft(
            @Nullable String name, @Nullable String description, @Nullable UUID brandId, Draft.Variant... variants) {
        return new Draft(name, description, brandId, UUID.randomUUID(), List.of(), null, List.of(), List.of(variants));
    }

    private static Draft.Variant variant(boolean sellable, @Nullable Money price) {
        return new Draft.Variant(UUID.randomUUID(), List.of(), sellable, price);
    }
}
