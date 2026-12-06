package com.commerce.catalog.persistence;

import com.commerce.catalog.domain.ProductState;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import org.jspecify.annotations.Nullable;

/**
 * Identity and lifecycle of a product. The public content columns stay empty until the first publish, so this entity
 * does not map them yet. A command sets the version, because a change of variants alone must also increase it.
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
}
