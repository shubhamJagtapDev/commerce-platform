package com.commerce.catalog.web;

import com.commerce.catalog.application.CommandReceipt;
import com.commerce.catalog.domain.CommandOperation;
import com.commerce.catalog.domain.CommandResultState;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

@Schema(description = "What a command did. A retry returns the same receipt.")
record ReceiptResponse(
        UUID commandId,
        CommandOperation operation,
        UUID productId,

        @Schema(description = "Only for a command on one variant.") @Nullable
        UUID variantId,

        CommandResultState state,
        long version,
        Instant appliedAt) {

    static ReceiptResponse of(CommandReceipt receipt) {
        return new ReceiptResponse(
                receipt.commandId(),
                receipt.operation(),
                receipt.productId(),
                receipt.variantId(),
                receipt.state(),
                receipt.version(),
                receipt.appliedAt());
    }
}
