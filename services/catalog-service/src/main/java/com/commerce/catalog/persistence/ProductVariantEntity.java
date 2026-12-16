package com.commerce.catalog.persistence;

import com.commerce.catalog.domain.Money;
import com.commerce.catalog.domain.Variant;
import com.commerce.catalog.problem.VariantIdentityConflictException;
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

/** One public variant. The database never deletes it and never changes its ID or options. */
@Entity
@Table(name = "product_variant")
public class ProductVariantEntity {
    @EmbeddedId
    private ProductVariantId id;

    // The driver returns each element of a domain array as PGobject, so the read uses the base type.
    @JdbcTypeCode(SqlTypes.ARRAY)
    @ColumnTransformer(read = "cast(option_names as varchar[])")
    @Column(name = "option_names", nullable = false, updatable = false)
    private List<String> optionNames;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @ColumnTransformer(read = "cast(option_values as varchar[])")
    @Column(name = "option_values", nullable = false, updatable = false)
    private List<String> optionValues;

    @Column(name = "price", columnDefinition = "inr_amount")
    private @Nullable BigDecimal price;

    @Column(name = "sellable", nullable = false)
    private boolean sellable;

    @Column(name = "listed", nullable = false)
    private boolean listed;

    protected ProductVariantEntity() {}

    ProductVariantEntity(UUID productId, List<String> optionNames, Variant variant) {
        this.id = new ProductVariantId(productId, variant.variantId());
        this.optionNames = optionNames;
        this.optionValues = variant.optionValues();
        updateOffer(variant);
    }

    UUID variantId() {
        return id.variantId();
    }

    void relist(List<String> draftOptionNames, Variant variant) {
        if (!optionNames.equals(draftOptionNames) || !optionValues.equals(variant.optionValues())) {
            throw new VariantIdentityConflictException();
        }
        updateOffer(variant);
    }

    private void updateOffer(Variant variant) {
        this.price = variant.price() == null ? null : variant.price().amount();
        this.sellable = variant.sellable();
        this.listed = true;
    }

    public boolean isSellable() {
        return sellable;
    }

    /** Stops the sale now. The variant stays listed and is shown as unavailable. */
    void stopSale() {
        this.sellable = false;
    }

    List<String> optionNames() {
        return optionNames;
    }

    Variant toVariant() {
        return new Variant(id.variantId(), optionValues, sellable, price == null ? null : new Money(price));
    }
}
