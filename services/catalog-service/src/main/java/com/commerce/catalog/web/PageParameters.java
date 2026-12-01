package com.commerce.catalog.web;

import com.commerce.catalog.problem.InvalidRequestException;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** The {@code after} and {@code limit} query parameters of a list request. */
record PageParameters(@Nullable UUID after, int limit) {
    static final int DEFAULT_LIMIT = 50;
    static final int MAX_LIMIT = 50;

    static PageParameters parse(@Nullable String after, @Nullable String limit) {
        return new PageParameters(parseAfter(after), parseLimit(limit));
    }

    private static @Nullable UUID parseAfter(@Nullable String after) {
        if (after == null) {
            return null;
        }
        try {
            return UUID.fromString(after);
        } catch (IllegalArgumentException exception) {
            throw new InvalidRequestException("The after parameter is not an ID", exception);
        }
    }

    private static int parseLimit(@Nullable String limit) {
        if (limit == null) {
            return DEFAULT_LIMIT;
        }
        int parsed;
        try {
            parsed = Integer.parseInt(limit);
        } catch (NumberFormatException exception) {
            throw new InvalidRequestException("The limit parameter is not a number", exception);
        }
        if (parsed < 1 || parsed > MAX_LIMIT) {
            throw new InvalidRequestException("The limit parameter is out of range");
        }
        return parsed;
    }
}
