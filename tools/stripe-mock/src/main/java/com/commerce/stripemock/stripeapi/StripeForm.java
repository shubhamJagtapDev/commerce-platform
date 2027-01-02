package com.commerce.stripemock.stripeapi;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

public final class StripeForm {
    /** An endpoint that takes {@code metadata[<key>]} lists this among its accepted names. */
    public static final String METADATA = "metadata[]";

    private static final Pattern DIGITS = Pattern.compile("[0-9]+");
    private static final String METADATA_PREFIX = "metadata[";
    private static final int MAX_METADATA_KEYS = 50;
    private static final int MAX_METADATA_KEY_LENGTH = 40;
    private static final int MAX_METADATA_VALUE_LENGTH = 500;
    /** The order of api.md, section 2.5. The order of {@code String} is UTF-16, which differs for characters such as emoji. */
    private static final Comparator<String> UTF_8_BYTE_ORDER =
            Comparator.comparing((text) -> text.getBytes(StandardCharsets.UTF_8), Arrays::compareUnsigned);

    private final SortedMap<String, String> parameters;

    StripeForm(Map<String, String> parameters) {
        this.parameters = Collections.unmodifiableSortedMap(new TreeMap<>(parameters));
    }

    /** The SHA-256 of the text in api.md, section 2.5: method, path, then one line for each parameter. */
    byte[] requestHash(String method, String path) {
        StringBuilder text = new StringBuilder();
        text.append(method).append("\n").append(path).append("\n");
        parameters.entrySet().stream()
                .sorted(Map.Entry.comparingByKey(UTF_8_BYTE_ORDER))
                .forEach(parameter -> text.append(parameter.getKey())
                        .append("=")
                        .append(parameter.getValue())
                        .append("\n"));
        return Sha256Hasher.of(text.toString());
    }

    /**
     * Call this first in each endpoint. All unknown names are reported before the names that stripe-mock does not
     * support (api.md, section 2.3).
     */
    public void rejectUnknown(Set<String> accepted, Set<String> notSupported) {
        for (String name : parameters.keySet()) {
            boolean listedForEndpoint = accepted.contains(name)
                    || (isMetadata(name) && accepted.contains(METADATA))
                    || notSupported.contains(baseName(name));
            if (!listedForEndpoint) {
                throw StripeException.unknownParameter(name);
            }
        }
        parameters.forEach((name, value) -> {
            if (notSupported.contains(baseName(name))) {
                throw StripeException.notSupported(name, value);
            }
        });
    }

    /** For an accepted name with a value that stripe-mock does not support, such as {@code confirm=true}. */
    public void rejectValue(String name, String value) {
        if (value.equals(parameters.get(name))) {
            throw StripeException.notSupported(name, value);
        }
    }

    public String requiredText(String name) {
        String value = parameters.get(name);
        if (value == null) {
            throw StripeException.missingParameter(name);
        }
        return value;
    }

    public long requiredInteger(String name) {
        return integerOf(name, requiredText(name));
    }

    /** An empty value is a bad integer, not a missing one. */
    public @Nullable Long optionalInteger(String name) {
        String value = parameters.get(name);
        return value == null ? null : integerOf(name, value);
    }

    public @Nullable Boolean optionalBoolean(String name) {
        String value = parameters.get(name);
        if (value == null) {
            return null;
        }
        return switch (value) {
            case "true" -> true;
            case "false" -> false;
            default -> throw StripeException.invalidValue(name, "Invalid boolean: " + value);
        };
    }

    /** An empty value counts as not sent. */
    public @Nullable String optionalText(String name) {
        String value = parameters.get(name);
        return value == null || value.isEmpty() ? null : value;
    }

    /** The choice whose text is the value of the parameter. */
    public <T> @Nullable T optionalChoice(String name, List<T> choices, Function<T, String> text) {
        String value = parameters.get(name);
        if (value == null) {
            return null;
        }
        return choices.stream()
                .filter(choice -> text.apply(choice).equals(value))
                .findFirst()
                .orElseThrow(() -> StripeException.invalidValue(
                        name,
                        "Invalid " + name + ": must be one of "
                                + String.join(", ", choices.stream().map(text).toList())));
    }

    /** {@code metadata[order_id]=O-42} becomes {@code order_id -> O-42}. An empty value is left out. */
    public Map<String, String> metadata() {
        Map<String, String> metadata = new TreeMap<>();
        parameters.forEach((name, value) -> {
            if (isMetadata(name) && !value.isEmpty()) {
                metadata.put(name.substring(METADATA_PREFIX.length(), name.length() - 1), value);
            }
        });
        if (metadata.size() > MAX_METADATA_KEYS
                || metadata.keySet().stream().anyMatch(key -> key.length() > MAX_METADATA_KEY_LENGTH)
                || metadata.values().stream().anyMatch(value -> value.length() > MAX_METADATA_VALUE_LENGTH)) {
            throw StripeException.invalidValue(
                    "metadata",
                    "Invalid metadata: at most %d keys, %d characters a key, %d a value."
                            .formatted(MAX_METADATA_KEYS, MAX_METADATA_KEY_LENGTH, MAX_METADATA_VALUE_LENGTH));
        }
        return Collections.unmodifiableMap(metadata);
    }

    /** The label of a new payment intent. The column {@code payment_intent.scenario_label} uses the same rule. */
    public @Nullable String scenarioLabel() {
        Map<String, String> metadata = metadata();
        String scenario = metadata.get("scenario");
        return scenario == null ? metadata.get("order_id") : scenario;
    }

    private static String baseName(String name) {
        int bracket = name.indexOf('[');
        return bracket < 0 ? name : name.substring(0, bracket);
    }

    private static long integerOf(String name, String value) {
        if (DIGITS.matcher(value).matches()) {
            try {
                return Long.parseLong(value);
            } catch (NumberFormatException tooLarge) {
                // Falls through to the same error.
            }
        }
        throw StripeException.invalidInteger(name, value);
    }

    private static boolean isMetadata(String name) {
        return name.startsWith(METADATA_PREFIX) && name.endsWith("]");
    }
}
