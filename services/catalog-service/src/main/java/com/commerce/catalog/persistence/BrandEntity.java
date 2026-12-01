package com.commerce.catalog.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;
import lombok.Getter;
import org.hibernate.annotations.Immutable;

/** A brand name maintainers can choose. Seed data; the service never writes it. */
@Entity
@Immutable
@Table(name = "brand")
@Getter
public class BrandEntity {
    @Id
    @Column(name = "id", nullable = false)
    private UUID id;

    @Column(name = "name", nullable = false)
    private String name;

    protected BrandEntity() {}
}
