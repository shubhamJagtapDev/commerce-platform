package com.commerce.orderprocessing.platform.persistence;

import java.sql.SQLException;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * Reads the PostgreSQL error code of a failure. The exception class is not enough: a lock timeout arrives as
 * {@code UncategorizedSQLException}.
 */
public final class DatabaseErrors {

    private DatabaseErrors() {}

    /**
     * The first SQLState in the cause chain, for example {@code 55P03} for a lock timeout (lld.md, 9.4). It is empty
     * when the pool has no free connection, and when the connection was lost inside a transaction.
     */
    public static Optional<String> sqlState(Throwable failure) {
        for (@Nullable Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql && sql.getSQLState() != null) {
                return Optional.of(sql.getSQLState());
            }
        }
        return Optional.empty();
    }
}
