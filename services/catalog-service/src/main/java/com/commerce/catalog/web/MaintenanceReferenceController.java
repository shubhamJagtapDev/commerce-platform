package com.commerce.catalog.web;

import com.commerce.catalog.application.BrandView;
import com.commerce.catalog.application.CategoryView;
import com.commerce.catalog.application.ReferencePage;
import com.commerce.catalog.application.ReferenceQueries;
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
public class MaintenanceReferenceController {
    private final ReferenceQueries queries;

    MaintenanceReferenceController(ReferenceQueries queries) {
        this.queries = queries;
    }

    @GetMapping("/categories")
    ResponseEntity<ReferencePageResponse<CategoryResponse>> categories(
            JwtAuthenticationToken authentication,
            @RequestParam(required = false) @Nullable String after,
            @RequestParam(required = false) @Nullable String limit) {
        PageParameters page = PageParameters.parse(after, limit);
        ReferencePage<CategoryView> result =
                queries.categories(issuer(authentication), subject(authentication), page.after(), page.limit());
        return noStore(new ReferencePageResponse<>(
                result.items().stream()
                        .map(item -> new CategoryResponse(item.categoryId(), item.parentId(), item.name()))
                        .toList(),
                result.hasMore(),
                result.nextAfter()));
    }

    @GetMapping("/brands")
    ResponseEntity<ReferencePageResponse<BrandResponse>> brands(
            JwtAuthenticationToken authentication,
            @RequestParam(required = false) @Nullable String after,
            @RequestParam(required = false) @Nullable String limit) {
        PageParameters page = PageParameters.parse(after, limit);
        ReferencePage<BrandView> result =
                queries.brands(issuer(authentication), subject(authentication), page.after(), page.limit());
        return noStore(new ReferencePageResponse<>(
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
