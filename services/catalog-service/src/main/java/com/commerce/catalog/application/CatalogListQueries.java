package com.commerce.catalog.application;

import com.commerce.catalog.persistence.BrandEntity;
import com.commerce.catalog.persistence.BrandRepository;
import com.commerce.catalog.persistence.CategoryEntity;
import com.commerce.catalog.persistence.CategoryRepository;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read-only lists that a maintainer uses to choose a category or brand. */
@Service
public class CatalogListQueries {
    private final CategoryRepository categories;
    private final BrandRepository brands;

    CatalogListQueries(CategoryRepository categories, BrandRepository brands) {
        this.categories = categories;
        this.brands = brands;
    }

    @Transactional(readOnly = true)
    public ListPage<CategoryView> categories(@Nullable UUID after, int limit) {
        Limit fetch = Limit.of(limit + 1);
        List<CategoryEntity> rows = after == null
                ? categories.findAllByOrderByIdAsc(fetch)
                : categories.findByIdGreaterThanOrderByIdAsc(after, fetch);
        return ListPage.of(
                rows,
                limit,
                entity -> new CategoryView(entity.getId(), entity.getParentId(), entity.getName()),
                CategoryView::categoryId);
    }

    @Transactional(readOnly = true)
    public ListPage<BrandView> brands(@Nullable UUID after, int limit) {
        Limit fetch = Limit.of(limit + 1);
        List<BrandEntity> rows = after == null
                ? brands.findAllByOrderByIdAsc(fetch)
                : brands.findByIdGreaterThanOrderByIdAsc(after, fetch);
        return ListPage.of(rows, limit, entity -> new BrandView(entity.getId(), entity.getName()), BrandView::brandId);
    }
}
