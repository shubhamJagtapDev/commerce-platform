package com.commerce.catalog.application;

import com.commerce.catalog.domain.CommandOperation;
import com.commerce.catalog.domain.CommandResultState;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * What a command did. A retry returns the same receipt, even if the product changed later.
 *
 * @param replayed true when this call changed nothing because an earlier call already applied the command
 */
public record CommandReceipt(
        UUID commandId,
        CommandOperation operation,
        UUID productId,
        @Nullable UUID variantId,
        CommandResultState state,
        long version,
        Instant appliedAt,
        boolean replayed) {}
