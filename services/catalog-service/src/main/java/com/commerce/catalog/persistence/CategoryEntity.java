package com.commerce.catalog.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;
import lombok.Getter;
import org.hibernate.annotations.Immutable;
import org.jspecify.annotations.Nullable;

/** A main category (no parent) or a subcategory of one. Seed data; the service never writes it. */
@Entity
@Immutable
@Table(name = "category")
@Getter
public class CategoryEntity {
    @Id
    @Column(name = "id", nullable = false)
    private UUID id;

    @Column(name = "parent_id")
    private @Nullable UUID parentId;

    @Column(name = "name", nullable = false)
    private String name;

    protected CategoryEntity() {}
}
