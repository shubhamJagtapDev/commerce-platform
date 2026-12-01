package com.commerce.catalog.web;

import com.commerce.catalog.application.BrandView;
import com.commerce.catalog.application.CatalogListQueries;
import com.commerce.catalog.application.CategoryView;
import com.commerce.catalog.application.ListPage;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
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
@Tag(name = "Catalog maintenance lists")
@ApiResponse(responseCode = "400", description = "The after or limit parameter is not valid.", content = @Content)
@ApiResponse(responseCode = "401", description = "A valid Catalog access token is required.", content = @Content)
@ApiResponse(responseCode = "403", description = "No active maintainer grant.", content = @Content)
public class MaintenanceListsController {
    private static final String AFTER_DESCRIPTION = "The nextAfter value of the previous page.";
    private static final String LIMIT_DESCRIPTION = "Page size.";

    private final CatalogListQueries queries;

    MaintenanceListsController(CatalogListQueries queries) {
        this.queries = queries;
    }

    @GetMapping("/categories")
    @Operation(summary = "List the approved categories in ID order")
    @ApiResponse(responseCode = "200", description = "One page.", useReturnTypeSchema = true)
    ResponseEntity<ListPageResponse<CategoryResponse>> categories(
            JwtAuthenticationToken authentication,
            @Parameter(description = AFTER_DESCRIPTION, schema = @Schema(type = "string", format = "uuid"))
                    @RequestParam(required = false)
                    @Nullable
                    String after,
            @Parameter(
                            description = LIMIT_DESCRIPTION,
                            schema = @Schema(type = "integer", minimum = "1", maximum = "50", defaultValue = "50"))
                    @RequestParam(required = false)
                    @Nullable
                    String limit) {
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
    @Operation(summary = "List the approved brands in ID order")
    @ApiResponse(responseCode = "200", description = "One page.", useReturnTypeSchema = true)
    ResponseEntity<ListPageResponse<BrandResponse>> brands(
            JwtAuthenticationToken authentication,
            @Parameter(description = AFTER_DESCRIPTION, schema = @Schema(type = "string", format = "uuid"))
                    @RequestParam(required = false)
                    @Nullable
                    String after,
            @Parameter(
                            description = LIMIT_DESCRIPTION,
                            schema = @Schema(type = "integer", minimum = "1", maximum = "50", defaultValue = "50"))
                    @RequestParam(required = false)
                    @Nullable
                    String limit) {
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
