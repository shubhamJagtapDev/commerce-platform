package com.commerce.catalog.application;

import com.commerce.catalog.catalogsecurity.ActiveMaintainerCheck;
import com.commerce.catalog.persistence.BrandEntity;
import com.commerce.catalog.persistence.BrandRepository;
import com.commerce.catalog.persistence.CategoryEntity;
import com.commerce.catalog.persistence.CategoryRepository;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;

/** Read-only lists that a maintainer uses to choose a category or brand. */
@Service
public class CatalogListQueries {
    private final CatalogTransactions transactions;
    private final ActiveMaintainerCheck maintainerCheck;
    private final CategoryRepository categories;
    private final BrandRepository brands;

    CatalogListQueries(
            CatalogTransactions transactions,
            ActiveMaintainerCheck maintainerCheck,
            CategoryRepository categories,
            BrandRepository brands) {
        this.transactions = transactions;
        this.maintainerCheck = maintainerCheck;
        this.categories = categories;
        this.brands = brands;
    }

    public ListPage<CategoryView> categories(String issuer, String subject, @Nullable UUID after, int limit) {
        return transactions.read(() -> {
            maintainerCheck.requireActive(issuer, subject);
            Limit fetch = Limit.of(limit + 1);
            List<CategoryEntity> rows = after == null
                    ? categories.findAllByOrderByIdAsc(fetch)
                    : categories.findByIdGreaterThanOrderByIdAsc(after, fetch);
            return ListPage.of(
                    rows,
                    limit,
                    entity -> new CategoryView(entity.getId(), entity.getParentId(), entity.getName()),
                    CategoryView::categoryId);
        });
    }

    public ListPage<BrandView> brands(String issuer, String subject, @Nullable UUID after, int limit) {
        return transactions.read(() -> {
            maintainerCheck.requireActive(issuer, subject);
            Limit fetch = Limit.of(limit + 1);
            List<BrandEntity> rows = after == null
                    ? brands.findAllByOrderByIdAsc(fetch)
                    : brands.findByIdGreaterThanOrderByIdAsc(after, fetch);
            return ListPage.of(
                    rows, limit, entity -> new BrandView(entity.getId(), entity.getName()), BrandView::brandId);
        });
    }
}
