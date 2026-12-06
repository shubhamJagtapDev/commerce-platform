package com.commerce.catalog.application;

import com.commerce.catalog.catalogsecurity.ActiveMaintainerCheck;
import com.commerce.catalog.catalogsecurity.exceptions.IdempotencyConflictException;
import com.commerce.catalog.domain.CommandOperation;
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
import com.commerce.catalog.problem.DraftInvalidException;
import com.commerce.catalog.problem.LifecycleConflictException;
import com.commerce.catalog.problem.ProductNotFoundException;
import com.commerce.catalog.problem.PublicationIncompleteException;
import com.commerce.catalog.problem.VersionConflictException;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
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
        return recordCommand(grantId, request, CommandOperation.CREATE_DRAFT, product, now);
    }

    /** Replaces the complete draft of one version of a product. The version increases by exactly one. */
    @Transactional
    public CommandReceipt replaceDraft(
            CommandRequest request, UUID productId, long expectedVersion, DraftProposal proposal) {
        // The lock order is always grant, then product.
        UUID grantId = maintainerCheck.lockActive(request.issuer(), request.subject());
        Optional<ProductCommandEntity> applied =
                commands.findByGrantIdAndIdempotencyKey(grantId, request.idempotencyKey());
        // A retry gets its receipt without a look at the product, which can have changed since.
        if (applied.isPresent() && applied.get().hasRequestHash(request.requestHash())) {
            return receipt(applied.get(), true);
        }
        ProductEntity product = products.lockById(productId).orElseThrow(ProductNotFoundException::new);
        // The key belongs to another request. An unknown product is reported before this.
        if (applied.isPresent()) {
            throw new IdempotencyConflictException();
        }
        if (product.getVersion() != expectedVersion) {
            throw new VersionConflictException(product.getVersion());
        }
        Draft draft = validDraft(proposal);
        Instant now = now();
        store.replaceDraft(product, draft, now);
        return recordCommand(grantId, request, CommandOperation.REPLACE_DRAFT, product, now);
    }

    /**
     * Publishes the draft of one version: all content and variants become public in this transaction, or nothing
     * changes. Only a product that was never published can be published here.
     */
    @Transactional
    public CommandReceipt publish(CommandRequest request, UUID productId, long expectedVersion) {
        // The lock order is always grant, then product.
        UUID grantId = maintainerCheck.lockActive(request.issuer(), request.subject());
        Optional<ProductCommandEntity> applied =
                commands.findByGrantIdAndIdempotencyKey(grantId, request.idempotencyKey());
        // A retry gets its receipt without a look at the product, which can have changed since.
        if (applied.isPresent() && applied.get().hasRequestHash(request.requestHash())) {
            return receipt(applied.get(), true);
        }
        ProductEntity product = products.lockById(productId).orElseThrow(ProductNotFoundException::new);
        if (applied.isPresent()) {
            throw new IdempotencyConflictException();
        }
        if (product.getVersion() != expectedVersion) {
            throw new VersionConflictException(product.getVersion());
        }
        // Publishing a product that is already published is a change of a published product: a later slice (COM-40).
        // A withdrawn product can only be reactivated.
        if (product.getState() != ProductState.DRAFT) {
            throw new LifecycleConflictException();
        }
        Draft draft = store.readDraft(productId);
        List<Violation> missing = PublishPolicy.missingParts(draft);
        if (!missing.isEmpty()) {
            throw new PublicationIncompleteException(missing);
        }
        Instant now = now();
        store.publish(product, draft, brandNameOf(draft), now);
        return recordCommand(grantId, request, CommandOperation.PUBLISH, product, now);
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
            UUID grantId, CommandRequest request, CommandOperation operation, ProductEntity product, Instant now) {
        ProductCommandEntity command = new ProductCommandEntity(
                UUID.randomUUID(), grantId, request.idempotencyKey(), request.requestHash(), operation, product, now);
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
