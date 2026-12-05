package com.commerce.catalog.persistence;

import com.commerce.catalog.domain.Draft;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.List;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import org.hibernate.annotations.ColumnTransformer;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.jspecify.annotations.Nullable;

/** The private draft of one product. Its variants are separate rows. */
@Entity
@Table(name = "product_draft")
@Getter(AccessLevel.PACKAGE)
public class ProductDraftEntity {
    @Id
    @Column(name = "product_id", nullable = false)
    private UUID productId;

    @Column(name = "name")
    private @Nullable String name;

    @Column(name = "short_description")
    private @Nullable String shortDescription;

    @Column(name = "brand_id")
    private @Nullable UUID brandId;

    @Column(name = "category_id", nullable = false)
    private UUID categoryId;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "image_urls", nullable = false)
    private List<String> imageUrls;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "long_description")
    private @Nullable String longDescription;

    // The driver returns each element of a domain array as PGobject, so the read uses the base type.
    @JdbcTypeCode(SqlTypes.ARRAY)
    @ColumnTransformer(read = "cast(option_names as varchar[])")
    @Column(name = "option_names", nullable = false)
    private List<String> optionNames;

    protected ProductDraftEntity() {}

    ProductDraftEntity(UUID productId, Draft draft) {
        this.productId = productId;
        replaceWith(draft);
    }

    /** Replaces the complete content. The variants are separate rows. */
    final void replaceWith(Draft draft) {
        this.name = draft.name();
        this.shortDescription = draft.shortDescription();
        this.brandId = draft.brandId();
        this.categoryId = draft.categoryId();
        this.imageUrls = draft.imageUrls();
        this.longDescription = draft.longDescription();
        this.optionNames = draft.optionNames();
    }

    Draft toDraft(List<ProductDraftVariantEntity> variants) {
        return new Draft(
                name,
                shortDescription,
                brandId,
                categoryId,
                imageUrls,
                longDescription,
                optionNames,
                variants.stream().map(ProductDraftVariantEntity::toVariant).toList());
    }
}
