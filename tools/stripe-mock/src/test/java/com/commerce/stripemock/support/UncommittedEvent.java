package com.commerce.stripemock.support;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.concurrent.ThreadLocalRandom;

/**
 * An event that is due now, in the test's own open transaction. No other connection sees it before {@link #commit}.
 * {@link #close} undoes an insert that was not committed.
 */
public final class UncommittedEvent implements AutoCloseable {

    private final Connection connection;
    private final String id;

    private UncommittedEvent(Connection connection, String id) {
        this.connection = connection;
        this.id = id;
    }

    /** The insert names no delivery column, so their defaults make the event due (schema.md, section 2.2). */
    public static UncommittedEvent insert(StripeMockTestApplication stripeMock, String label) throws SQLException {
        String id = "evt_%024d".formatted(ThreadLocalRandom.current().nextLong(Long.MAX_VALUE));
        String body = """
                {"id":"%s","object":"event","api_version":"2025-12-15.clover","type":"payment_intent.succeeded",\
                "data":{"object":{"object":"payment_intent","metadata":{"order_id":"%s"}}}}""".formatted(id, label);
        Connection connection = stripeMock.dataSource().getConnection();
        try {
            connection.setAutoCommit(false);
            try (PreparedStatement insert = connection.prepareStatement("""
                    insert into stripe_mock.event (id, type, scenario_label, body, created_at)
                    values (?, 'payment_intent.succeeded', ?, ?, now())
                    """)) {
                insert.setString(1, id);
                insert.setString(2, label);
                insert.setString(3, body);
                insert.executeUpdate();
            }
            return new UncommittedEvent(connection, id);
        } catch (SQLException | RuntimeException failed) {
            connection.close();
            throw failed;
        }
    }

    public String id() {
        return id;
    }

    public void commit() throws SQLException {
        connection.commit();
    }

    @Override
    public void close() throws SQLException {
        try (connection) {
            connection.rollback();
        }
    }
}
