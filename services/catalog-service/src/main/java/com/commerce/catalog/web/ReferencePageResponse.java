package com.commerce.catalog.web;

import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

record ReferencePageResponse<T>(
        List<T> items, boolean hasMore, @Nullable UUID nextAfter) {}
