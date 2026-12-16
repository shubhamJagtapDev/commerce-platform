package com.commerce.catalog.persistence;

import com.commerce.catalog.domain.Money;
import com.commerce.catalog.domain.Variant;
import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.hibernate.annotations.ColumnTransformer;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.jspecify.annotations.Nullable;

/** One variant of a private draft. */
@Entity
@Table(name = "product_draft_variant")
public class ProductDraftVariantEntity {
    @EmbeddedId
    private ProductVariantId id;

    // The driver returns each element of a domain array as PGobject, so the read uses the base type.
    @JdbcTypeCode(SqlTypes.ARRAY)
    @ColumnTransformer(read = "cast(option_values as varchar[])")
    @Column(name = "option_values", nullable = false)
    private List<String> optionValues;

    @Column(name = "price", columnDefinition = "inr_amount")
    private @Nullable BigDecimal price;

    @Column(name = "sellable", nullable = false)
    private boolean sellable;

    protected ProductDraftVariantEntity() {}

    ProductDraftVariantEntity(UUID productId, Variant variant) {
        this.id = new ProductVariantId(productId, variant.variantId());
        this.optionValues = variant.optionValues();
        this.price = variant.price() == null ? null : variant.price().amount();
        this.sellable = variant.sellable();
    }

    /** Makes the next publish keep the sale of this variant stopped. */
    void stopSale() {
        this.sellable = false;
    }

    Variant toVariant() {
        return new Variant(id.variantId(), optionValues, sellable, price == null ? null : new Money(price));
    }
}
