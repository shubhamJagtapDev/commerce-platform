package com.commerce.catalog.persistence;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

public interface ProductCommandRepository extends Repository<ProductCommandEntity, UUID> {
    Optional<ProductCommandEntity> findByGrantIdAndIdempotencyKey(UUID grantId, String idempotencyKey);
}
