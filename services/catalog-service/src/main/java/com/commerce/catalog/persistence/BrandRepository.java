package com.commerce.catalog.persistence;

import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;

public interface BrandRepository extends JpaRepository<BrandEntity, UUID> {
    List<BrandEntity> findAllByOrderByIdAsc(Limit limit);

    List<BrandEntity> findByIdGreaterThanOrderByIdAsc(UUID after, Limit limit);
}
