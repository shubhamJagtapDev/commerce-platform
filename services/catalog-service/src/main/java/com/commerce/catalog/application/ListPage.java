package com.commerce.catalog.application;

import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/** One page of a list ordered by ID. {@code nextAfter} is the last ID of this page when more items follow. */
public record ListPage<T>(
        List<T> items, boolean hasMore, @Nullable UUID nextAfter) {

    /** Builds a page from {@code limit + 1} fetched rows. The extra row tells whether another page exists. */
    static <E, V> ListPage<V> of(List<E> rows, int limit, Function<E, V> toView, Function<V, UUID> idOf) {
        boolean hasMore = rows.size() > limit;
        List<V> items = rows.stream().limit(limit).map(toView).toList();
        UUID nextAfter = hasMore ? idOf.apply(items.getLast()) : null;
        return new ListPage<>(items, hasMore, nextAfter);
    }
}
