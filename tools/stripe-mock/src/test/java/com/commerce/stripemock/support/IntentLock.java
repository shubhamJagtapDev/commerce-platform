package com.commerce.stripemock.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;

/**
 * Holds the row lock of one intent in the test's own transaction, so that a confirm or a cancel must wait.
 * {@link #close} releases it. stripe-mock stops to wait after 3 s ({@code lock_timeout}).
 */
public final class IntentLock implements AutoCloseable {

    private final StripeMockTestApplication stripeMock;
    private final Connection connection;

    private IntentLock(StripeMockTestApplication stripeMock, Connection connection) {
        this.stripeMock = stripeMock;
        this.connection = connection;
    }

    public static IntentLock hold(StripeMockTestApplication stripeMock, String intentId) throws SQLException {
        Connection connection = stripeMock.dataSource().getConnection();
        try {
            connection.setAutoCommit(false);
            // The same lock mode that Hibernate uses. It does not block the foreign key check of a new charge.
            try (PreparedStatement lock = connection.prepareStatement(
                    "select id from stripe_mock.payment_intent where id = ? for no key update")) {
                lock.setString(1, intentId);
                try (ResultSet row = lock.executeQuery()) {
                    assertThat(row.next()).as("intent %s exists", intentId).isTrue();
                }
            }
            return new IntentLock(stripeMock, connection);
        } catch (SQLException | RuntimeException | AssertionError failed) {
            connection.close();
            throw failed;
        }
    }

    /** Returns when this number of calls waits. The limit is below the {@code lock_timeout} of stripe-mock. */
    public void awaitWaitingCalls(int calls) {
        await().atMost(Duration.ofMillis(2_500))
                .pollInterval(Duration.ofMillis(20))
                .until(() -> waitingCalls() == calls);
    }

    private int waitingCalls() {
        return stripeMock.jdbc().sql("""
                        select count(*) from pg_stat_activity
                         where datname = current_database() and cardinality(pg_blocking_pids(pid)) > 0
                        """).query(Integer.class).single();
    }

    @Override
    public void close() throws SQLException {
        try (connection) {
            connection.rollback();
        }
    }
}
