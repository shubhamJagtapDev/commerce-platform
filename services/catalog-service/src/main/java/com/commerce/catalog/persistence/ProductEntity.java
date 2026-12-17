package com.commerce.catalog.persistence;

import com.commerce.catalog.domain.Draft;
import com.commerce.catalog.domain.ProductState;
import com.commerce.catalog.domain.PublicContent;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import lombok.Getter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.jspecify.annotations.Nullable;

/**
 * Identity, lifecycle, and public content of a product. The public content columns stay empty until the first
 * publish, and a publish copies the complete draft into them. A command sets the version, because a change of
 * variants alone must also increase it.
 */
@Entity
@Table(name = "product")
@Getter
public class ProductEntity {
    @Id
    @Column(name = "id", nullable = false)
    private UUID id;

    @Enumerated(EnumType.STRING)
    @Column(name = "state", nullable = false)
    private ProductState state;

    @Column(name = "version", nullable = false)
    private long version;

    @Column(name = "name")
    private @Nullable String name;

    @Column(name = "short_description")
    private @Nullable String shortDescription;

    @Column(name = "brand_id")
    private @Nullable UUID brandId;

    @Column(name = "brand_name")
    private @Nullable String brandName;

    @Column(name = "category_id")
    private @Nullable UUID categoryId;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "image_urls")
    private @Nullable List<String> imageUrls;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "long_description")
    private @Nullable String longDescription;

    @Column(name = "first_published_at")
    private @Nullable Instant firstPublishedAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected ProductEntity() {}

    /** A new product: a private draft at version 0. */
    ProductEntity(UUID id, Instant now) {
        this.id = id;
        this.state = ProductState.DRAFT;
        this.version = 0;
        this.createdAt = now;
        this.updatedAt = now;
    }

    /** Records one more applied command. */
    void advanceVersion(Instant now) {
        this.version++;
        this.updatedAt = now;
    }

    /**
     * Copies the complete draft to the public content and makes the product published. The caller has checked that
     * the draft is complete.
     */
    void publish(Draft draft, String brandName, Instant now) {
        this.name = draft.name();
        this.shortDescription = draft.shortDescription();
        this.brandId = draft.brandId();
        this.brandName = brandName;
        this.categoryId = draft.categoryId();
        this.imageUrls = draft.imageUrls();
        this.longDescription = draft.longDescription();
        this.state = ProductState.PUBLISHED;
        if (firstPublishedAt == null) {
            firstPublishedAt = now;
        }
        advanceVersion(now);
    }

    /**
     * Records that the sale of one public variant stopped. Without another sellable variant, the product is withdrawn
     * in the same commit, because a published product must have one.
     */
    void stopVariantSale(boolean anotherVariantIsSellable, Instant now) {
        if (!anotherVariantIsSellable) {
            this.state = ProductState.WITHDRAWN;
        }
        advanceVersion(now);
    }

    /** The public content of a product that has been published. The variants are the listed ones. */
    PublicContent toPublicContent(List<ProductVariantEntity> variants) {
        // Every listed variant of a product has the same option names.
        List<String> optionNames =
                variants.isEmpty() ? List.of() : variants.get(0).optionNames();
        return new PublicContent(
                Objects.requireNonNull(name),
                Objects.requireNonNull(shortDescription),
                Objects.requireNonNull(brandId),
                Objects.requireNonNull(brandName),
                Objects.requireNonNull(categoryId),
                Objects.requireNonNull(imageUrls),
                longDescription,
                optionNames,
                variants.stream().map(ProductVariantEntity::toVariant).toList());
    }
}
