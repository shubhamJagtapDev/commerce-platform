package com.commerce.stripemock.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;

/**
 * Holds the lock of one row in the test's own transaction, so that a call that needs the row must wait.
 * {@link #close} releases it. stripe-mock stops to wait after 3 s ({@code lock_timeout}).
 */
public final class RowLock implements AutoCloseable {

    private final StripeMockTestApplication stripeMock;
    private final Connection connection;

    private RowLock(StripeMockTestApplication stripeMock, Connection connection) {
        this.stripeMock = stripeMock;
        this.connection = connection;
    }

    /** A confirm or a cancel of the intent waits. */
    public static RowLock ofIntent(StripeMockTestApplication stripeMock, String intentId) throws SQLException {
        return hold(stripeMock, "select id from stripe_mock.payment_intent where id = ? for no key update", intentId);
    }

    /** A refund of the charge waits. */
    public static RowLock ofCharge(StripeMockTestApplication stripeMock, String chargeId) throws SQLException {
        return hold(stripeMock, "select id from stripe_mock.charge where id = ? for no key update", chargeId);
    }

    /** The job skips the refund. */
    public static RowLock ofRefund(StripeMockTestApplication stripeMock, String refundId) throws SQLException {
        return hold(stripeMock, "select id from stripe_mock.refund where id = ? for no key update", refundId);
    }

    /** A call that matches the rule waits. */
    public static RowLock ofFaultRule(StripeMockTestApplication stripeMock, String ruleId) throws SQLException {
        return hold(
                stripeMock,
                "select id from stripe_mock.fault_rule where id = cast(? as uuid) for no key update",
                ruleId);
    }

    /** The same lock mode that Hibernate uses. It does not block the foreign key check of a new child row. */
    private static RowLock hold(StripeMockTestApplication stripeMock, String lockSql, String id) throws SQLException {
        Connection connection = stripeMock.dataSource().getConnection();
        try {
            connection.setAutoCommit(false);
            try (PreparedStatement lock = connection.prepareStatement(lockSql)) {
                lock.setString(1, id);
                try (ResultSet row = lock.executeQuery()) {
                    assertThat(row.next()).as("row %s exists", id).isTrue();
                }
            }
            return new RowLock(stripeMock, connection);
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

    /** A second call does nothing, so a test can release the lock early. */
    @Override
    public void close() throws SQLException {
        if (connection.isClosed()) {
            return;
        }
        try (connection) {
            connection.rollback();
        }
    }
}
