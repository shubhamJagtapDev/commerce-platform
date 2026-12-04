package com.commerce.catalog.persistence;

import com.commerce.catalog.domain.Draft;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Repository;

/**
 * Stores a product with its private draft over three tables, and its command records. It uses {@code persist}, because {@code save} on a row with its own ID first
 * reads the row, which would be one extra query for each variant. The caller owns the transaction.
 */
@Repository
public class ProductStore {
    private final EntityManager entities;

    ProductStore(EntityManager entities) {
        this.entities = entities;
    }

    /** Inserts a new product with its private draft. */
    public ProductEntity insert(UUID productId, Draft draft, Instant now) {
        ProductEntity product = new ProductEntity(productId, now);
        entities.persist(product);
        entities.persist(new ProductDraftEntity(productId, draft));
        draft.variants().forEach(variant -> entities.persist(new ProductDraftVariantEntity(productId, variant)));
        return product;
    }

    public void insert(ProductCommandEntity command) {
        entities.persist(command);
    }

    /** The draft of an existing product. Every product has one. Variants are in ID order. */
    public Draft readDraft(UUID productId) {
        List<ProductDraftVariantEntity> variants = entities.createQuery(
                        "select variant from ProductDraftVariantEntity variant"
                                + " where variant.id.productId = :productId order by variant.id.variantId",
                        ProductDraftVariantEntity.class)
                .setParameter("productId", productId)
                .getResultList();
        ProductDraftEntity draft = entities.find(ProductDraftEntity.class, productId);
        if (draft == null) {
            throw new IllegalStateException("A product has no draft");
        }
        return draft.toDraft(variants);
    }
}
