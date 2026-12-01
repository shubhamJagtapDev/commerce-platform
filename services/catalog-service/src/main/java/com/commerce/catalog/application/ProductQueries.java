package com.commerce.catalog.application;

import com.commerce.catalog.catalogsecurity.ActiveMaintainerCheck;
import com.commerce.catalog.domain.ProductState;
import com.commerce.catalog.persistence.ProductDraftStore;
import com.commerce.catalog.persistence.ProductEntity;
import com.commerce.catalog.persistence.ProductRepository;
import com.commerce.catalog.persistence.ProductSummary;
import com.commerce.catalog.problem.ProductNotFoundException;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;

/** Reads of products by a maintainer. */
@Service
public class ProductQueries {
    private final CatalogTransactions transactions;
    private final ActiveMaintainerCheck maintainerCheck;
    private final ProductRepository products;
    private final ProductDraftStore drafts;

    ProductQueries(
            CatalogTransactions transactions,
            ActiveMaintainerCheck maintainerCheck,
            ProductRepository products,
            ProductDraftStore drafts) {
        this.transactions = transactions;
        this.maintainerCheck = maintainerCheck;
        this.products = products;
        this.drafts = drafts;
    }

    public ProductView product(String issuer, String subject, UUID productId) {
        return transactions.read(() -> {
            maintainerCheck.requireActive(issuer, subject);
            ProductEntity product = products.findById(productId).orElseThrow(ProductNotFoundException::new);
            return new ProductView(
                    product.getId(),
                    product.getState(),
                    product.getVersion(),
                    product.getFirstPublishedAt(),
                    drafts.read(productId));
        });
    }

    public ListPage<ProductSummaryView> products(
            String issuer, String subject, ProductState state, @Nullable UUID after, int limit) {
        return transactions.read(() -> {
            maintainerCheck.requireActive(issuer, subject);
            Limit fetch = Limit.of(limit + 1);
            List<ProductSummary> rows =
                    after == null ? products.findFirstPage(state, fetch) : products.findPageAfter(state, after, fetch);
            return ListPage.of(
                    rows,
                    limit,
                    row -> new ProductSummaryView(row.productId(), row.version(), row.state(), row.name()),
                    ProductSummaryView::productId);
        });
    }
}
