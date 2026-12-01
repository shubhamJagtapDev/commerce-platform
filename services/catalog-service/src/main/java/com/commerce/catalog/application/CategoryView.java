package com.commerce.catalog.application;

import java.util.UUID;
import org.jspecify.annotations.Nullable;

public record CategoryView(UUID categoryId, @Nullable UUID parentId, String name) {}
