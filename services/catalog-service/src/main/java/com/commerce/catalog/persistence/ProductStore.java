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
        insertVariants(productId, draft);
        return product;
    }

    /** Replaces the complete draft of a product that the caller has locked, and increases its version by one. */
    public void replaceDraft(ProductEntity product, Draft draft, Instant now) {
        UUID productId = product.getId();
        product.advanceVersion(now);
        // All old variants go first: a variant row must match the option count of its draft, and two variants can
        // exchange their option values.
        entities.createQuery("delete from ProductDraftVariantEntity variant where variant.id.productId = :productId")
                .setParameter("productId", productId)
                .executeUpdate();
        draftOf(productId).replaceWith(draft);
        // Hibernate runs inserts before updates, so the new option count must be written now.
        entities.flush();
        insertVariants(productId, draft);
    }

    private void insertVariants(UUID productId, Draft draft) {
        draft.variants().forEach(variant -> entities.persist(new ProductDraftVariantEntity(productId, variant)));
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
        return draftOf(productId).toDraft(variants);
    }

    private ProductDraftEntity draftOf(UUID productId) {
        ProductDraftEntity draft = entities.find(ProductDraftEntity.class, productId);
        if (draft == null) {
            throw new IllegalStateException("A product has no draft");
        }
        return draft;
    }
}
