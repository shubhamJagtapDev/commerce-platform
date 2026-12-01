package com.commerce.catalog.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import java.util.UUID;

/** A variant is identified only together with its product. */
@Embeddable
public record ProductVariantId(
        @Column(name = "product_id", nullable = false) UUID productId,
        @Column(name = "variant_id", nullable = false) UUID variantId) {}
