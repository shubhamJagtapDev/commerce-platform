package com.commerce.catalog.domain;

import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/** Reads an ID in the canonical form. {@link UUID#fromString} alone also accepts shorter forms. */
public final class UuidText {
    private static final Pattern CANONICAL =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    private UuidText() {}

    public static Optional<UUID> parse(String text) {
        return CANONICAL.matcher(text).matches() ? Optional.of(UUID.fromString(text)) : Optional.empty();
    }
}
