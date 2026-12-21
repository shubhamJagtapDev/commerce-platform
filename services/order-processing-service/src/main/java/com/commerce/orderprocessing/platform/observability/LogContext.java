package com.commerce.orderprocessing.platform.observability;

import org.jspecify.annotations.Nullable;
import org.slf4j.MDC;

/**
 * Puts a field on every log line of the current thread until the block ends:
 *
 * <pre>{@code
 * try (var ignored = LogContext.with(LogField.ORDER_ID, orderId.value())) {
 *     ...
 * }
 * }</pre>
 *
 * <p>The fields belong to one thread. Work that moves to another thread, such as the resolver pool, sets them again.
 */
public final class LogContext implements AutoCloseable {

    private final String key;
    private final @Nullable String previous;

    private LogContext(String key, @Nullable String previous) {
        this.key = key;
        this.previous = previous;
    }

    public static LogContext with(LogField field, Object value) {
        LogContext context = new LogContext(field.key(), MDC.get(field.key()));
        MDC.put(field.key(), value.toString());
        return context;
    }

    /** Gives an outer block its value back. {@code MDC.putCloseable} would remove it. */
    @Override
    public void close() {
        if (previous == null) {
            MDC.remove(key);
        } else {
            MDC.put(key, previous);
        }
    }
}
