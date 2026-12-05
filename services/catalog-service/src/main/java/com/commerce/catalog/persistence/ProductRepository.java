package com.commerce.catalog.persistence;

import com.commerce.catalog.domain.ProductState;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

public interface ProductRepository extends Repository<ProductEntity, UUID> {
    Optional<ProductEntity> findById(UUID id);

    /** Locks the product until the current transaction ends, so that two commands cannot use one version. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select product from ProductEntity product where product.id = :id")
    Optional<ProductEntity> lockById(@Param("id") UUID id);

    @Query("""
            select new com.commerce.catalog.persistence.ProductSummary(
                product.id, product.version, product.state, draft.name)
            from ProductEntity product
            join ProductDraftEntity draft on draft.productId = product.id
            where product.state = :state
            order by product.id
            """)
    List<ProductSummary> findFirstPage(@Param("state") ProductState state, Limit limit);

    @Query("""
            select new com.commerce.catalog.persistence.ProductSummary(
                product.id, product.version, product.state, draft.name)
            from ProductEntity product
            join ProductDraftEntity draft on draft.productId = product.id
            where product.state = :state and product.id > :after
            order by product.id
            """)
    List<ProductSummary> findPageAfter(@Param("state") ProductState state, @Param("after") UUID after, Limit limit);
}
