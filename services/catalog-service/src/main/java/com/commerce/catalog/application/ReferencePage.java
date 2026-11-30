package com.commerce.catalog.application;

import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** One page of a list ordered by ID. {@code nextAfter} is the last ID of this page when more items follow. */
public record ReferencePage<T>(
        List<T> items, boolean hasMore, @Nullable UUID nextAfter) {}
