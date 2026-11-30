package com.commerce.catalog.persistence;

import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CategoryRepository extends JpaRepository<CategoryEntity, UUID> {
    List<CategoryEntity> findAllByOrderByIdAsc(Limit limit);

    List<CategoryEntity> findByIdGreaterThanOrderByIdAsc(UUID after, Limit limit);
}
