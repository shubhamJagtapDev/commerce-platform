package com.commerce.catalog.domain;

import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * What a command left behind. A discarded product has no row to read this from, so the command states it.
 *
 * @param variantId only for a command on one variant
 */
public record CommandOutcome(UUID productId, @Nullable UUID variantId, CommandResultState state, long version) {}
