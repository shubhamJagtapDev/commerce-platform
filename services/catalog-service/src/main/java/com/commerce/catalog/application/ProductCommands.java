package com.commerce.catalog.application;

import com.commerce.catalog.catalogsecurity.ActiveMaintainerCheck;
import com.commerce.catalog.catalogsecurity.exceptions.IdempotencyConflictException;
import com.commerce.catalog.domain.CommandOperation;
import com.commerce.catalog.domain.CommandResultState;
import com.commerce.catalog.domain.Draft;
import com.commerce.catalog.domain.DraftProposal;
import com.commerce.catalog.domain.DraftResult;
import com.commerce.catalog.domain.DraftRules;
import com.commerce.catalog.domain.ProductState;
import com.commerce.catalog.domain.PublishPolicy;
import com.commerce.catalog.domain.Violation;
import com.commerce.catalog.persistence.BrandRepository;
import com.commerce.catalog.persistence.CategoryRepository;
import com.commerce.catalog.persistence.ProductCommandEntity;
import com.commerce.catalog.persistence.ProductCommandRepository;
import com.commerce.catalog.persistence.ProductEntity;
import com.commerce.catalog.persistence.ProductRepository;
import com.commerce.catalog.persistence.ProductStore;
import com.commerce.catalog.persistence.ProductVariantEntity;
import com.commerce.catalog.problem.DraftInvalidException;
import com.commerce.catalog.problem.LifecycleConflictException;
import com.commerce.catalog.problem.ProductNotFoundException;
import com.commerce.catalog.problem.PublicationIncompleteException;
import com.commerce.catalog.problem.VariantNotFoundException;
import com.commerce.catalog.problem.VersionConflictException;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiFunction;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Changes of the catalog by a maintainer. Each command is one transaction and is safe to retry. */
@Service
public class ProductCommands {
    private final ActiveMaintainerCheck maintainerCheck;
    private final ProductCommandRepository commands;
    private final ProductRepository products;
    private final ProductStore store;
    private final BrandRepository brands;
    private final DraftRules draftRules;
    private final Clock clock;

    ProductCommands(
            ActiveMaintainerCheck maintainerCheck,
            ProductCommandRepository commands,
            ProductRepository products,
            ProductStore store,
            BrandRepository brands,
            CategoryRepository categories,
            Clock clock) {
        this.maintainerCheck = maintainerCheck;
        this.commands = commands;
        this.products = products;
        this.store = store;
        this.brands = brands;
        this.draftRules = new DraftRules(brands::existsById, categories::existsById);
        this.clock = clock;
    }

    /** Creates a product with a private draft at version 0. */
    @Transactional
    public CommandReceipt createDraft(CommandRequest request, DraftProposal proposal) {
        // The grant lock makes the commands of one maintainer run one at a time, so a second request with the
        // same key always sees the command row of the first one.
        UUID grantId = maintainerCheck.lockActive(request.issuer(), request.subject());
        Optional<ProductCommandEntity> applied =
                commands.findByGrantIdAndIdempotencyKey(grantId, request.idempotencyKey());
        if (applied.isPresent()) {
            return replay(applied.get(), request);
        }
        Draft draft = validDraft(proposal);
        Instant now = now();
        ProductEntity product = store.insert(UUID.randomUUID(), draft, now);
        return recordCommand(
                grantId,
                request,
                CommandOperation.CREATE_DRAFT,
                product.getId(),
                null,
                CommandResultState.of(product.getState()),
                product.getVersion(),
                now);
    }

    /** Replaces the complete draft of one version of a product. The version increases by exactly one. */
    @Transactional
    public CommandReceipt replaceDraft(
            CommandRequest request, UUID productId, long expectedVersion, DraftProposal proposal) {
        return changeProduct(
                request, productId, expectedVersion, CommandOperation.REPLACE_DRAFT, null, (product, now) -> {
                    store.replaceDraft(product, validDraft(proposal), now);
                    return CommandResultState.of(product.getState());
                });
    }

    /**
     * Publishes the draft of one version: all content and variants become public in this transaction, or nothing
     * changes. The same command publishes later edits.
     */
    @Transactional
    public CommandReceipt publish(CommandRequest request, UUID productId, long expectedVersion) {
        return changeProduct(request, productId, expectedVersion, CommandOperation.PUBLISH, null, this::publishDraft);
    }

    /**
     * Stops the sale of one sellable public variant now, and of the same variant in the draft. Other draft edits stay
     * private. The withdrawal of the last sellable variant also withdraws the product, in the same commit.
     */
    @Transactional
    public CommandReceipt withdrawVariant(
            CommandRequest request, UUID productId, UUID variantId, long expectedVersion) {
        return changeProduct(
                request, productId, expectedVersion, CommandOperation.WITHDRAW_VARIANT, variantId, (product, now) -> {
                    withdrawSellableVariant(product, variantId, now);
                    return CommandResultState.of(product.getState());
                });
    }

    /** Deletes a product that was never published, with its draft. The command row stays as the stored receipt. */
    @Transactional
    public CommandReceipt discard(CommandRequest request, UUID productId, long expectedVersion) {
        return changeProduct(request, productId, expectedVersion, CommandOperation.DISCARD, null, this::discardDraft);
    }

    /**
     * The steps of every command on an existing product, inside the transaction of the caller: lock the grant,
     * answer a used key, lock the product, compare the version, apply the change, record the command.
     */
    private CommandReceipt changeProduct(
            CommandRequest request,
            UUID productId,
            long expectedVersion,
            CommandOperation operation,
            @Nullable UUID variantId,
            BiFunction<ProductEntity, Instant, CommandResultState> change) {
        // The lock order is always grant, then product.
        UUID grantId = maintainerCheck.lockActive(request.issuer(), request.subject());
        Optional<ProductCommandEntity> applied =
                commands.findByGrantIdAndIdempotencyKey(grantId, request.idempotencyKey());
        // A used key decides the response without a look at the product: a retry gets its receipt, even if the
        // product changed since, and another request gets a conflict.
        if (applied.isPresent()) {
            return replay(applied.get(), request);
        }
        ProductEntity product = products.lockById(productId).orElseThrow(ProductNotFoundException::new);
        if (product.getVersion() != expectedVersion) {
            throw new VersionConflictException(product.getVersion());
        }
        Instant now = now();
        CommandResultState resultState = change.apply(product, now);
        // Each command adds exactly 1, also a discard, whose product row is gone.
        return recordCommand(grantId, request, operation, productId, variantId, resultState, expectedVersion + 1, now);
    }

    private CommandResultState publishDraft(ProductEntity product, Instant now) {
        // A withdrawn product can only be reactivated.
        if (product.getState() == ProductState.WITHDRAWN) {
            throw new LifecycleConflictException();
        }
        Draft draft = store.readDraft(product.getId());
        List<Violation> missing = PublishPolicy.missingParts(draft);
        if (!missing.isEmpty()) {
            throw new PublicationIncompleteException(missing);
        }
        store.publish(product, draft, brandNameOf(draft), now);
        return CommandResultState.of(product.getState());
    }

    /** The checks that follow the check table of api.md, in the order that "Withdraw a variant" in api.md gives. */
    private void withdrawSellableVariant(ProductEntity product, UUID variantId, Instant now) {
        if (product.getState() != ProductState.PUBLISHED) {
            throw new LifecycleConflictException();
        }
        ProductVariantEntity variant =
                store.findPublicVariant(product.getId(), variantId).orElseThrow(VariantNotFoundException::new);
        if (!variant.isSellable()) {
            throw new LifecycleConflictException();
        }
        store.withdrawVariant(product, variant, now);
    }

    private CommandResultState discardDraft(ProductEntity product, Instant now) {
        // A published or withdrawn product is never deleted.
        if (product.getState() != ProductState.DRAFT) {
            throw new LifecycleConflictException();
        }
        store.discard(product);
        return CommandResultState.DISCARDED;
    }

    /** A complete draft has a brand, and the foreign key of the draft keeps it. */
    private String brandNameOf(Draft draft) {
        UUID brandId = Objects.requireNonNull(draft.brandId());
        return brands.findById(brandId)
                .orElseThrow(() -> new IllegalStateException("A complete draft has an unknown brand"))
                .getName();
    }

    private Draft validDraft(DraftProposal proposal) {
        return switch (draftRules.check(proposal)) {
            case DraftResult.Valid valid -> valid.draft();
            case DraftResult.Invalid invalid -> throw new DraftInvalidException(invalid.violations());
        };
    }

    /** PostgreSQL keeps microseconds, so the first receipt must not have more than a later one. */
    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private CommandReceipt recordCommand(
            UUID grantId,
            CommandRequest request,
            CommandOperation operation,
            UUID productId,
            @Nullable UUID variantId,
            CommandResultState resultState,
            long resultVersion,
            Instant now) {
        ProductCommandEntity command = new ProductCommandEntity(
                UUID.randomUUID(),
                grantId,
                request.idempotencyKey(),
                request.requestHash(),
                operation,
                productId,
                variantId,
                resultState,
                resultVersion,
                now);
        store.insert(command);
        return receipt(command, false);
    }

    private static CommandReceipt replay(ProductCommandEntity applied, CommandRequest request) {
        if (!applied.hasRequestHash(request.requestHash())) {
            throw new IdempotencyConflictException();
        }
        return receipt(applied, true);
    }

    private static CommandReceipt receipt(ProductCommandEntity command, boolean replayed) {
        return new CommandReceipt(
                command.getId(),
                command.getOperation(),
                command.getProductId(),
                command.getVariantId(),
                command.getResultState(),
                command.getResultVersion(),
                command.getAppliedAt(),
                replayed);
    }
}
