package com.commerce.catalog.application;

import com.commerce.catalog.catalogsecurity.ActiveMaintainerCheck;
import com.commerce.catalog.persistence.BrandEntity;
import com.commerce.catalog.persistence.BrandRepository;
import com.commerce.catalog.persistence.CategoryEntity;
import com.commerce.catalog.persistence.CategoryRepository;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read-only lists that a maintainer uses to choose a category or brand. */
@Service
public class ReferenceQueries {
    private final ActiveMaintainerCheck maintainerCheck;
    private final CategoryRepository categories;
    private final BrandRepository brands;

    ReferenceQueries(ActiveMaintainerCheck maintainerCheck, CategoryRepository categories, BrandRepository brands) {
        this.maintainerCheck = maintainerCheck;
        this.categories = categories;
        this.brands = brands;
    }

    @Transactional(readOnly = true)
    public ReferencePage<CategoryView> categories(String issuer, String subject, @Nullable UUID after, int limit) {
        maintainerCheck.requireActive(issuer, subject);
        // One extra row tells the caller whether another page exists.
        Limit fetch = Limit.of(limit + 1);
        List<CategoryEntity> rows = after == null
                ? categories.findAllByOrderByIdAsc(fetch)
                : categories.findByIdGreaterThanOrderByIdAsc(after, fetch);
        return page(
                rows,
                limit,
                entity -> new CategoryView(entity.getId(), entity.getParentId(), entity.getName()),
                CategoryView::categoryId);
    }

    @Transactional(readOnly = true)
    public ReferencePage<BrandView> brands(String issuer, String subject, @Nullable UUID after, int limit) {
        maintainerCheck.requireActive(issuer, subject);
        Limit fetch = Limit.of(limit + 1);
        List<BrandEntity> rows = after == null
                ? brands.findAllByOrderByIdAsc(fetch)
                : brands.findByIdGreaterThanOrderByIdAsc(after, fetch);
        return page(rows, limit, entity -> new BrandView(entity.getId(), entity.getName()), BrandView::brandId);
    }

    private static <E, V> ReferencePage<V> page(
            List<E> rows, int limit, Function<E, V> toView, Function<V, UUID> idOf) {
        boolean hasMore = rows.size() > limit;
        List<V> items = rows.stream().limit(limit).map(toView).toList();
        UUID nextAfter = hasMore ? idOf.apply(items.getLast()) : null;
        return new ReferencePage<>(items, hasMore, nextAfter);
    }
}
