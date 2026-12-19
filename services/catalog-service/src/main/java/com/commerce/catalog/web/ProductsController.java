package com.commerce.catalog.web;

import com.commerce.catalog.application.CommandReceipt;
import com.commerce.catalog.application.ListPage;
import com.commerce.catalog.application.ProductCommands;
import com.commerce.catalog.application.ProductQueries;
import com.commerce.catalog.application.ProductSummaryView;
import com.commerce.catalog.application.ProductView;
import com.commerce.catalog.domain.ProductState;
import com.commerce.catalog.domain.UuidText;
import com.commerce.catalog.problem.InvalidRequestException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(ProductsController.PATH)
@Tag(name = "Catalog maintenance products")
@ApiResponse(responseCode = "400", description = "The request is not readable.", content = @Content)
@ApiResponse(responseCode = "401", description = "A valid Catalog access token is required.", content = @Content)
@ApiResponse(responseCode = "403", description = "No active maintainer grant.", content = @Content)
public class ProductsController {
    static final String PATH = "/api/v1/catalog/maintenance/products";
    private static final String REPLAYED_HEADER = "Idempotency-Replayed";
    private static final int DEFAULT_LIMIT = 20;

    private final ProductCommands commands;
    private final ProductQueries queries;
    private final CommandRequestReader requestReader;

    ProductsController(ProductCommands commands, ProductQueries queries, CommandRequestReader requestReader) {
        this.commands = commands;
        this.queries = queries;
        this.requestReader = requestReader;
    }

    @PostMapping
    @Operation(
            summary = "Create a product with a private draft",
            description = "Safe to retry: the same key with the same bytes returns the same receipt.")
    @Parameter(
            name = "Idempotency-Key",
            in = ParameterIn.HEADER,
            required = true,
            description = "A new random key for each new command.",
            schema = @Schema(type = "string", pattern = "^[A-Za-z0-9_-]{16,128}$"))
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            required = true,
            content =
                    @Content(
                            mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = CreateProductRequest.class)))
    @ApiResponse(
            responseCode = "201",
            description = "The draft exists.",
            useReturnTypeSchema = true,
            headers = {
                @Header(name = "Location", description = "The path of the product."),
                @Header(name = REPLAYED_HEADER, description = "true on a retry. Otherwise absent.")
            })
    @ApiResponse(responseCode = "409", description = "The key was used for another request.", content = @Content)
    @ApiResponse(responseCode = "413", description = "The body is over 256 KiB.", content = @Content)
    @ApiResponse(responseCode = "415", description = "The body is not JSON.", content = @Content)
    @ApiResponse(
            responseCode = "422",
            description = "A supplied value is invalid. The violations list names each field.",
            content = @Content)
    ResponseEntity<ReceiptResponse> create(
            JwtAuthenticationToken authentication, @Parameter(hidden = true) HttpServletRequest httpRequest) {
        CommandRequestReader.Command<CreateProductRequest> command =
                requestReader.read(httpRequest, authentication, CreateProductRequest.class);
        DraftRequest draft = requireDraft(command.body().draft());
        CommandReceipt receipt = commands.createDraft(command.request(), draft.toProposal());
        return receiptResponse(ResponseEntity.created(URI.create(PATH + "/" + receipt.productId())), receipt);
    }

    @PutMapping("/{productId}/draft")
    @Operation(
            summary = "Replace the complete private draft of one version",
            description = "Safe to retry: the same key with the same bytes returns the same receipt.")
    @Parameter(
            name = "Idempotency-Key",
            in = ParameterIn.HEADER,
            required = true,
            description = "A new random key for each new command.",
            schema = @Schema(type = "string", pattern = "^[A-Za-z0-9_-]{16,128}$"))
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            required = true,
            content =
                    @Content(
                            mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ReplaceDraftRequest.class)))
    @ApiResponse(
            responseCode = "200",
            description = "The draft is replaced and the version increased by one.",
            useReturnTypeSchema = true,
            headers = @Header(name = REPLAYED_HEADER, description = "true on a retry. Otherwise absent."))
    @ApiResponse(responseCode = "404", description = "No product has this ID.", content = @Content)
    @ApiResponse(
            responseCode = "409",
            description =
                    "The version is old (the problem has currentVersion), or the key was used for another request.",
            content = @Content)
    @ApiResponse(responseCode = "413", description = "The body is over 256 KiB.", content = @Content)
    @ApiResponse(responseCode = "415", description = "The body is not JSON.", content = @Content)
    @ApiResponse(
            responseCode = "422",
            description = "A supplied value is invalid. The violations list names each field.",
            content = @Content)
    ResponseEntity<ReceiptResponse> replaceDraft(
            @Parameter(schema = @Schema(type = "string", format = "uuid")) @PathVariable String productId,
            JwtAuthenticationToken authentication,
            @Parameter(hidden = true) HttpServletRequest httpRequest) {
        CommandRequestReader.Command<ReplaceDraftRequest> command =
                requestReader.read(httpRequest, authentication, ReplaceDraftRequest.class);
        UUID id = parseProductId(productId);
        long expectedVersion = requireVersion(command.body().expectedVersion());
        DraftRequest draft = requireDraft(command.body().draft());
        CommandReceipt receipt = commands.replaceDraft(command.request(), id, expectedVersion, draft.toProposal());
        return receiptResponse(ResponseEntity.ok(), receipt);
    }

    @PostMapping("/{productId}/publish")
    @Operation(
            summary = "Publish the complete draft of one version",
            description = "Publish a draft or replace published content in one commit. Safe to retry: the"
                    + " same key with the same bytes returns the same receipt.")
    @Parameter(
            name = "Idempotency-Key",
            in = ParameterIn.HEADER,
            required = true,
            description = "A new random key for each new command.",
            schema = @Schema(type = "string", pattern = "^[A-Za-z0-9_-]{16,128}$"))
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            required = true,
            content =
                    @Content(
                            mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ExpectedVersionRequest.class)))
    @ApiResponse(
            responseCode = "200",
            description = "The product is published and the version increased by one.",
            useReturnTypeSchema = true,
            headers = @Header(name = REPLAYED_HEADER, description = "true on a retry. Otherwise absent."))
    @ApiResponse(responseCode = "404", description = "No product has this ID.", content = @Content)
    @ApiResponse(
            responseCode = "409",
            description = "The version is old (the problem has currentVersion), the key was used for another request,"
                    + " the product is withdrawn (LIFECYCLE_CONFLICT), or a public variant changes options"
                    + " (VARIANT_IDENTITY_CONFLICT).",
            content = @Content)
    @ApiResponse(responseCode = "413", description = "The body is over 256 KiB.", content = @Content)
    @ApiResponse(responseCode = "415", description = "The body is not JSON.", content = @Content)
    @ApiResponse(
            responseCode = "422",
            description = "The draft is not complete. The violations list names each missing field.",
            content = @Content)
    ResponseEntity<ReceiptResponse> publish(
            @Parameter(schema = @Schema(type = "string", format = "uuid")) @PathVariable String productId,
            JwtAuthenticationToken authentication,
            @Parameter(hidden = true) HttpServletRequest httpRequest) {
        CommandRequestReader.Command<ExpectedVersionRequest> command =
                requestReader.read(httpRequest, authentication, ExpectedVersionRequest.class);
        UUID id = parseProductId(productId);
        CommandReceipt receipt = commands.publish(
                command.request(), id, requireVersion(command.body().expectedVersion()));
        return receiptResponse(ResponseEntity.ok(), receipt);
    }

    @PostMapping("/{productId}/variants/{variantId}/withdraw")
    @Operation(
            summary = "Stop the sale of one public variant now",
            description = "The public variant and the same draft variant become not sellable. Other draft edits"
                    + " stay private. The withdrawal of the last sellable variant also withdraws the product, in"
                    + " the same commit. Safe to retry: the same key with the same bytes returns the same receipt.")
    @Parameter(
            name = "Idempotency-Key",
            in = ParameterIn.HEADER,
            required = true,
            description = "A new random key for each new command.",
            schema = @Schema(type = "string", pattern = "^[A-Za-z0-9_-]{16,128}$"))
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            required = true,
            content =
                    @Content(
                            mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ExpectedVersionRequest.class)))
    @ApiResponse(
            responseCode = "200",
            description = "The variant is not sellable and the version increased by one. The receipt state is"
                    + " WITHDRAWN when no sellable variant is left.",
            useReturnTypeSchema = true,
            headers = @Header(name = REPLAYED_HEADER, description = "true on a retry. Otherwise absent."))
    @ApiResponse(
            responseCode = "404",
            description = "No product has this ID (PRODUCT_NOT_FOUND), or the product has no public variant with this"
                    + " ID (VARIANT_NOT_FOUND).",
            content = @Content)
    @ApiResponse(
            responseCode = "409",
            description = "The version is old (the problem has currentVersion), the key was used for another request,"
                    + " or the product is not published or the variant is not sellable (LIFECYCLE_CONFLICT).",
            content = @Content)
    @ApiResponse(responseCode = "413", description = "The body is over 256 KiB.", content = @Content)
    @ApiResponse(responseCode = "415", description = "The body is not JSON.", content = @Content)
    ResponseEntity<ReceiptResponse> withdrawVariant(
            @Parameter(schema = @Schema(type = "string", format = "uuid")) @PathVariable String productId,
            @Parameter(schema = @Schema(type = "string", format = "uuid")) @PathVariable String variantId,
            JwtAuthenticationToken authentication,
            @Parameter(hidden = true) HttpServletRequest httpRequest) {
        CommandRequestReader.Command<ExpectedVersionRequest> command =
                requestReader.read(httpRequest, authentication, ExpectedVersionRequest.class);
        CommandReceipt receipt = commands.withdrawVariant(
                command.request(),
                parseId(productId, "product"),
                parseId(variantId, "variant"),
                requireVersion(command.body().expectedVersion()));
        return receiptResponse(ResponseEntity.ok(), receipt);
    }

    @PostMapping("/{productId}/discard")
    @Operation(
            summary = "Delete a product that was never published, with its draft",
            description = "Only a product in the state DRAFT can be discarded. The command record stays, so a retry"
                    + " with the same key and the same bytes returns the same receipt.")
    @Parameter(
            name = "Idempotency-Key",
            in = ParameterIn.HEADER,
            required = true,
            description = "A new random key for each new command.",
            schema = @Schema(type = "string", pattern = "^[A-Za-z0-9_-]{16,128}$"))
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            required = true,
            content =
                    @Content(
                            mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ExpectedVersionRequest.class)))
    @ApiResponse(
            responseCode = "200",
            description = "The product and its draft are deleted. The receipt state is DISCARDED.",
            useReturnTypeSchema = true,
            headers = @Header(name = REPLAYED_HEADER, description = "true on a retry. Otherwise absent."))
    @ApiResponse(responseCode = "404", description = "No product has this ID.", content = @Content)
    @ApiResponse(
            responseCode = "409",
            description = "The version is old (the problem has currentVersion), the key was used for another request,"
                    + " or the product was published (LIFECYCLE_CONFLICT).",
            content = @Content)
    @ApiResponse(responseCode = "413", description = "The body is over 256 KiB.", content = @Content)
    @ApiResponse(responseCode = "415", description = "The body is not JSON.", content = @Content)
    ResponseEntity<ReceiptResponse> discard(
            @Parameter(schema = @Schema(type = "string", format = "uuid")) @PathVariable String productId,
            JwtAuthenticationToken authentication,
            @Parameter(hidden = true) HttpServletRequest httpRequest) {
        CommandRequestReader.Command<ExpectedVersionRequest> command =
                requestReader.read(httpRequest, authentication, ExpectedVersionRequest.class);
        UUID id = parseProductId(productId);
        CommandReceipt receipt = commands.discard(
                command.request(), id, requireVersion(command.body().expectedVersion()));
        return receiptResponse(ResponseEntity.ok(), receipt);
    }

    @GetMapping
    @Operation(summary = "List products of one state in ID order")
    @ApiResponse(responseCode = "200", description = "One page.", useReturnTypeSchema = true)
    ResponseEntity<ListPageResponse<ProductSummaryResponse>> list(
            @Parameter(
                            required = true,
                            description = "The product state.",
                            schema = @Schema(implementation = ProductState.class))
                    @RequestParam(required = false)
                    @Nullable
                    String state,
            @Parameter(
                            description = "The nextAfter value of the previous page.",
                            schema = @Schema(type = "string", format = "uuid"))
                    @RequestParam(required = false)
                    @Nullable
                    String after,
            @Parameter(
                            description = "Page size.",
                            schema = @Schema(type = "integer", minimum = "1", maximum = "50", defaultValue = "20"))
                    @RequestParam(required = false)
                    @Nullable
                    String limit) {
        PageParameters page = PageParameters.parse(after, limit, DEFAULT_LIMIT);
        ListPage<ProductSummaryView> result = queries.products(parseState(state), page.after(), page.limit());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new ListPageResponse<>(
                        result.items().stream()
                                .map(item -> new ProductSummaryResponse(
                                        item.productId(), item.version(), item.state(), item.name()))
                                .toList(),
                        result.hasMore(),
                        result.nextAfter()));
    }

    @GetMapping("/{productId}")
    @Operation(summary = "Read the private draft and the public content of one product")
    @ApiResponse(responseCode = "200", description = "The product.", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "404", description = "No product has this ID.", content = @Content)
    ResponseEntity<ProductResponse> read(
            @Parameter(schema = @Schema(type = "string", format = "uuid")) @PathVariable String productId) {
        ProductView product = queries.product(parseProductId(productId));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ProductResponse.of(product));
    }

    private static UUID parseProductId(String productId) {
        return parseId(productId, "product");
    }

    private static UUID parseId(String id, String kind) {
        return UuidText.parse(id).orElseThrow(() -> new InvalidRequestException("The " + kind + " ID is malformed"));
    }

    private static long requireVersion(@Nullable Long expectedVersion) {
        if (expectedVersion == null || expectedVersion < 0) {
            throw new InvalidRequestException("The expected version is missing or negative");
        }
        return expectedVersion;
    }

    private static DraftRequest requireDraft(@Nullable DraftRequest draft) {
        if (draft == null) {
            throw new InvalidRequestException("The draft is missing");
        }
        return draft;
    }

    private static ResponseEntity<ReceiptResponse> receiptResponse(
            ResponseEntity.BodyBuilder response, CommandReceipt receipt) {
        response.cacheControl(CacheControl.noStore());
        if (receipt.replayed()) {
            response.header(REPLAYED_HEADER, "true");
        }
        return response.body(ReceiptResponse.of(receipt));
    }

    private static ProductState parseState(@Nullable String state) {
        for (ProductState candidate : ProductState.values()) {
            if (candidate.name().equals(state)) {
                return candidate;
            }
        }
        throw new InvalidRequestException("The state parameter is missing or unknown");
    }
}
