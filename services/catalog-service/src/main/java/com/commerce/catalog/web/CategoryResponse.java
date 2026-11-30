package com.commerce.catalog.web;

import java.util.UUID;
import org.jspecify.annotations.Nullable;

record CategoryResponse(UUID categoryId, @Nullable UUID parentId, String name) {}
