package com.commerce.catalog.web;

import com.commerce.catalog.application.BrandView;
import com.commerce.catalog.application.CatalogListQueries;
import com.commerce.catalog.application.CategoryView;
import com.commerce.catalog.application.ListPage;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/catalog/maintenance")
public class MaintenanceListsController {
    private final CatalogListQueries queries;

    MaintenanceListsController(CatalogListQueries queries) {
        this.queries = queries;
    }

    @GetMapping("/categories")
    ResponseEntity<ListPageResponse<CategoryResponse>> categories(
            JwtAuthenticationToken authentication,
            @RequestParam(required = false) @Nullable String after,
            @RequestParam(required = false) @Nullable String limit) {
        PageParameters page = PageParameters.parse(after, limit);
        ListPage<CategoryView> result =
                queries.categories(issuer(authentication), subject(authentication), page.after(), page.limit());
        return noStore(new ListPageResponse<>(
                result.items().stream()
                        .map(item -> new CategoryResponse(item.categoryId(), item.parentId(), item.name()))
                        .toList(),
                result.hasMore(),
                result.nextAfter()));
    }

    @GetMapping("/brands")
    ResponseEntity<ListPageResponse<BrandResponse>> brands(
            JwtAuthenticationToken authentication,
            @RequestParam(required = false) @Nullable String after,
            @RequestParam(required = false) @Nullable String limit) {
        PageParameters page = PageParameters.parse(after, limit);
        ListPage<BrandView> result =
                queries.brands(issuer(authentication), subject(authentication), page.after(), page.limit());
        return noStore(new ListPageResponse<>(
                result.items().stream()
                        .map(item -> new BrandResponse(item.brandId(), item.name()))
                        .toList(),
                result.hasMore(),
                result.nextAfter()));
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    private static String issuer(JwtAuthenticationToken authentication) {
        return Objects.requireNonNull(authentication.getToken().getIssuer()).toString();
    }

    private static String subject(JwtAuthenticationToken authentication) {
        return Objects.requireNonNull(authentication.getToken().getSubject());
    }
}
