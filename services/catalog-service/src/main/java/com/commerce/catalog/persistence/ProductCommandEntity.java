package com.commerce.catalog.persistence;

import com.commerce.catalog.domain.CommandOperation;
import com.commerce.catalog.domain.CommandResultState;
import com.commerce.catalog.domain.RequestHash;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Arrays;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import org.hibernate.annotations.Immutable;
import org.jspecify.annotations.Nullable;

/** One successful maintainer command: the stored receipt for a retry, and the audit record. */
@Entity
@Immutable
@Table(name = "product_command")
@Getter
public class ProductCommandEntity {
    @Id
    @Column(name = "id", nullable = false)
    private UUID id;

    @Column(name = "grant_id", nullable = false)
    private UUID grantId;

    @Column(name = "idempotency_key", nullable = false)
    private String idempotencyKey;

    @Getter(AccessLevel.NONE)
    @Column(name = "request_hash", nullable = false)
    private byte[] requestHash;

    @Enumerated(EnumType.STRING)
    @Column(name = "operation", nullable = false)
    private CommandOperation operation;

    @Column(name = "product_id", nullable = false)
    private UUID productId;

    @Column(name = "variant_id")
    private @Nullable UUID variantId;

    @Enumerated(EnumType.STRING)
    @Column(name = "result_state", nullable = false)
    private CommandResultState resultState;

    @Column(name = "result_version", nullable = false)
    private long resultVersion;

    @Column(name = "applied_at", nullable = false)
    private Instant appliedAt;

    protected ProductCommandEntity() {}

    public ProductCommandEntity(
            UUID id,
            UUID grantId,
            String idempotencyKey,
            RequestHash requestHash,
            CommandOperation operation,
            UUID productId,
            @Nullable UUID variantId,
            CommandResultState resultState,
            long resultVersion,
            Instant appliedAt) {
        this.id = id;
        this.grantId = grantId;
        this.idempotencyKey = idempotencyKey;
        this.requestHash = requestHash.bytes();
        this.operation = operation;
        this.productId = productId;
        this.variantId = variantId;
        this.resultState = resultState;
        this.resultVersion = resultVersion;
        this.appliedAt = appliedAt;
    }

    public boolean hasRequestHash(RequestHash hash) {
        return Arrays.equals(requestHash, hash.bytes());
    }
}
