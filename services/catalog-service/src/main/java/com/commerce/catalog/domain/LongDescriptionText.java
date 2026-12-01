package com.commerce.catalog.domain;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Writes a JSON value in the text form that PostgreSQL uses for {@code jsonb}: one space after a colon and a comma,
 * plain numbers, and only the required escapes. The byte length therefore equals the stored length.
 */
final class LongDescriptionText {
    static final int MAX_BYTES = 32 * 1024;

    /** PostgreSQL {@code numeric} has at most this many digits after the decimal point. */
    private static final int MAX_SCALE = 16_383;

    private final StringBuilder written = new StringBuilder();
    private @Nullable ViolationCode problem;

    LongDescriptionText(Map<?, ?> object) {
        write(object);
        if (problem == null && written.toString().getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            problem = ViolationCode.TOO_LONG;
        }
    }

    String text() {
        return written.toString();
    }

    /** Why this value cannot be stored, or null. The text is complete only when there is no problem. */
    @Nullable
    ViolationCode problem() {
        return problem;
    }

    private void write(@Nullable Object value) {
        // Stop early: a small request can expand to a very long text, because 1E+32000 is stored as 32,001 digits.
        if (problem == null && written.length() > MAX_BYTES) {
            problem = ViolationCode.TOO_LONG;
        }
        if (problem != null) {
            return;
        }
        switch (value) {
            case null -> written.append("null");
            case Map<?, ?> object -> {
                String separator = "";
                written.append('{');
                for (Map.Entry<?, ?> entry : object.entrySet()) {
                    written.append(separator);
                    writeText(String.valueOf(entry.getKey()));
                    written.append(": ");
                    write(entry.getValue());
                    separator = ", ";
                }
                written.append('}');
            }
            case List<?> list -> {
                String separator = "";
                written.append('[');
                for (Object element : list) {
                    written.append(separator);
                    write(element);
                    separator = ", ";
                }
                written.append(']');
            }
            case String string -> writeText(string);
            case Boolean bool -> written.append(bool);
            case BigDecimal decimal -> writeNumber(decimal);
            case BigInteger integer -> written.append(integer);
            case Integer integer -> written.append(integer);
            case Long integer -> written.append(integer);
            default -> throw new IllegalArgumentException("Not a JSON value: " + value.getClass());
        }
    }

    private void writeNumber(BigDecimal number) {
        // Check the size first: the plain form of 1E+999999999 would use all memory.
        if (number.scale() > MAX_SCALE || (long) number.precision() - number.scale() > MAX_BYTES) {
            problem = ViolationCode.TOO_LONG;
            return;
        }
        written.append(number.toPlainString());
    }

    private void writeText(String string) {
        if (!StorableText.isStorable(string)) {
            problem = ViolationCode.INVALID;
            return;
        }
        written.append('"');
        for (int index = 0; index < string.length(); index++) {
            char character = string.charAt(index);
            switch (character) {
                case '"' -> written.append("\\\"");
                case '\\' -> written.append("\\\\");
                case '\b' -> written.append("\\b");
                case '\f' -> written.append("\\f");
                case '\n' -> written.append("\\n");
                case '\r' -> written.append("\\r");
                case '\t' -> written.append("\\t");
                default -> {
                    if (character < ' ') {
                        written.append("\\u%04x".formatted((int) character));
                    } else {
                        written.append(character);
                    }
                }
            }
        }
        written.append('"');
    }
}
