package com.commerce.catalog.persistence;

import com.commerce.catalog.domain.Draft;
import com.commerce.catalog.domain.ProductState;
import com.commerce.catalog.domain.PublicContent;
import com.commerce.catalog.domain.Variant;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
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

    /**
     * Copies the draft of a product that the caller has locked into its public content, in one transaction. The
     * variants of the draft become the public variants.
     */
    public void publish(ProductEntity product, Draft draft, String brandName, Instant now) {
        product.publish(draft, brandName, now);
        UUID productId = product.getId();
        List<UUID> variantIds =
                draft.variants().stream().map(Variant::variantId).toList();
        // Release listed options before a new or returning ID claims them.
        entities.createQuery("""
                update ProductVariantEntity v set v.listed = false, v.sellable = false
                where v.id.productId = :productId and v.listed = true and v.id.variantId not in :variantIds
                """)
                .setParameter("productId", productId)
                .setParameter("variantIds", variantIds)
                .executeUpdate();
        Map<UUID, ProductVariantEntity> existing = entities
                .createQuery("""
                select v from ProductVariantEntity v
                where v.id.productId = :productId and v.id.variantId in :variantIds
                """, ProductVariantEntity.class)
                .setParameter("productId", productId)
                .setParameter("variantIds", variantIds)
                .getResultList()
                .stream()
                .collect(Collectors.toMap(ProductVariantEntity::variantId, Function.identity()));
        for (Variant variant : draft.variants()) {
            ProductVariantEntity current = existing.get(variant.variantId());
            if (current == null) {
                entities.persist(new ProductVariantEntity(productId, draft.optionNames(), variant));
            } else {
                current.relist(draft.optionNames(), variant);
            }
        }
    }

    /** The public variant with this ID, listed or not. Empty if the variant was never published. */
    public Optional<ProductVariantEntity> findPublicVariant(UUID productId, UUID variantId) {
        return Optional.ofNullable(
                entities.find(ProductVariantEntity.class, new ProductVariantId(productId, variantId)));
    }

    /**
     * Stops the sale of a sellable public variant of a product that the caller has locked, and of the same variant in
     * the draft, if the draft has it. All other draft edits stay private. Without another sellable public variant, the
     * product becomes withdrawn in the same commit.
     */
    public void withdrawVariant(ProductEntity product, ProductVariantEntity variant, Instant now) {
        UUID productId = product.getId();
        variant.stopSale();
        ProductDraftVariantEntity draftVariant =
                entities.find(ProductDraftVariantEntity.class, new ProductVariantId(productId, variant.variantId()));
        if (draftVariant != null) {
            draftVariant.stopSale();
        }
        boolean anotherVariantIsSellable = !entities.createQuery("""
                        select v.id.variantId from ProductVariantEntity v
                        where v.id.productId = :productId and v.sellable = true and v.id.variantId <> :variantId
                        """, UUID.class)
                .setParameter("productId", productId)
                .setParameter("variantId", variant.variantId())
                .setMaxResults(1)
                .getResultList()
                .isEmpty();
        product.stopVariantSale(anotherVariantIsSellable, now);
    }

    /**
     * Deletes a draft product that the caller has locked, with its draft. The database refuses to delete a product
     * that was ever published.
     */
    public void discard(ProductEntity product) {
        UUID productId = product.getId();
        entities.createQuery("delete from ProductDraftVariantEntity variant where variant.id.productId = :productId")
                .setParameter("productId", productId)
                .executeUpdate();
        entities.remove(draftOf(productId));
        entities.remove(product);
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

    /** The public content of a product, or null before its first publish. Listed variants are in ID order. */
    public @Nullable PublicContent readPublic(ProductEntity product) {
        if (product.getState() == ProductState.DRAFT) {
            return null;
        }
        List<ProductVariantEntity> variants = entities.createQuery(
                        "select variant from ProductVariantEntity variant"
                                + " where variant.id.productId = :productId and variant.listed = true"
                                + " order by variant.id.variantId",
                        ProductVariantEntity.class)
                .setParameter("productId", product.getId())
                .getResultList();
        return product.toPublicContent(variants);
    }

    private ProductDraftEntity draftOf(UUID productId) {
        ProductDraftEntity draft = entities.find(ProductDraftEntity.class, productId);
        if (draft == null) {
            throw new IllegalStateException("A product has no draft");
        }
        return draft;
    }
}
