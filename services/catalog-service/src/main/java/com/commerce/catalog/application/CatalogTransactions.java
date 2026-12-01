package com.commerce.catalog.application;

import com.commerce.catalog.problem.DependencyUnavailableException;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs each Catalog use case in one transaction with a total time limit, and reports an unavailable database as
 * {@link DependencyUnavailableException}.
 *
 * <p>This replaces {@code @Transactional} here for two reasons. Its timeout is in whole seconds, but the limit is
 * shorter. A failure to get a connection or to commit happens outside the annotated method, so the method cannot
 * translate it.
 */
@Component
class CatalogTransactions {
    private static final Duration LIMIT = Duration.ofMillis(500);

    /** SQLSTATE 25P04: PostgreSQL ended the session because the transaction reached its time limit. */
    private static final String TRANSACTION_TIMEOUT = "25P04";

    /** SQLSTATE classes: connection failure, insufficient resources, operator intervention. */
    private static final Set<String> UNAVAILABLE_CLASSES = Set.of("08", "53", "57");

    private final TransactionTemplate writes;
    private final TransactionTemplate snapshots;
    private final JdbcTemplate jdbc;

    CatalogTransactions(PlatformTransactionManager transactionManager, JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        writes = new TransactionTemplate(transactionManager);
        snapshots = new TransactionTemplate(transactionManager);
        snapshots.setReadOnly(true);
        // Every query of one read sees the same data, so a reader never mixes old and new content.
        snapshots.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    /** Commits all changes of the use case, or none. */
    <T> T write(Supplier<T> useCase) {
        return run(writes, useCase);
    }

    /** Reads from one snapshot. */
    <T> T read(Supplier<T> useCase) {
        return run(snapshots, useCase);
    }

    private <T> T run(TransactionTemplate transaction, Supplier<T> useCase) {
        AtomicReference<@Nullable DataAccessException> firstFailure = new AtomicReference<>();
        try {
            return transaction.execute(status -> {
                try {
                    // Local to this transaction: PostgreSQL resets it at commit or rollback.
                    jdbc.queryForObject(
                            "select set_config('transaction_timeout', ?, true)",
                            String.class,
                            Long.toString(LIMIT.toMillis()));
                    return useCase.get();
                } catch (DataAccessException exception) {
                    firstFailure.set(exception);
                    throw exception;
                }
            });
        } catch (DataAccessException | TransactionException exception) {
            // At the time limit PostgreSQL closes the connection. The rollback then fails too, and Spring reports only
            // the rollback failure, so the first failure tells the reason.
            DataAccessException first = firstFailure.get();
            Throwable reason = first == null ? exception : first;
            if (isUnavailable(reason)) {
                throw new DependencyUnavailableException(reason);
            }
            throw exception;
        }
    }

    private static boolean isUnavailable(Throwable failure) {
        for (@Nullable Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLTransientConnectionException) {
                return true;
            }
            if (cause instanceof SQLException sql && isUnavailable(sql.getSQLState())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isUnavailable(@Nullable String sqlState) {
        return sqlState != null
                && sqlState.length() == 5
                && (TRANSACTION_TIMEOUT.equals(sqlState) || UNAVAILABLE_CLASSES.contains(sqlState.substring(0, 2)));
    }
}
