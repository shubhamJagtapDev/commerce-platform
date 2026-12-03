package com.commerce.catalog.application;

import com.commerce.catalog.catalogsecurity.ActiveMaintainerCheck;
import com.commerce.catalog.domain.ProductState;
import com.commerce.catalog.persistence.ProductEntity;
import com.commerce.catalog.persistence.ProductRepository;
import com.commerce.catalog.persistence.ProductStore;
import com.commerce.catalog.persistence.ProductSummary;
import com.commerce.catalog.problem.ProductNotFoundException;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Reads of products by a maintainer. */
@Service
public class ProductQueries {
    private final ActiveMaintainerCheck maintainerCheck;
    private final ProductRepository products;
    private final ProductStore store;

    ProductQueries(ActiveMaintainerCheck maintainerCheck, ProductRepository products, ProductStore store) {
        this.maintainerCheck = maintainerCheck;
        this.products = products;
        this.store = store;
    }

    /** One snapshot for every query, so the draft and the public content always belong together. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ProductView product(String issuer, String subject, UUID productId) {
        maintainerCheck.requireActive(issuer, subject);
        ProductEntity product = products.findById(productId).orElseThrow(ProductNotFoundException::new);
        return new ProductView(
                product.getId(),
                product.getState(),
                product.getVersion(),
                product.getFirstPublishedAt(),
                store.readDraft(productId));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ListPage<ProductSummaryView> products(
            String issuer, String subject, ProductState state, @Nullable UUID after, int limit) {
        maintainerCheck.requireActive(issuer, subject);
        Limit fetch = Limit.of(limit + 1);
        List<ProductSummary> rows =
                after == null ? products.findFirstPage(state, fetch) : products.findPageAfter(state, after, fetch);
        return ListPage.of(
                rows,
                limit,
                row -> new ProductSummaryView(row.productId(), row.version(), row.state(), row.name()),
                ProductSummaryView::productId);
    }
}
