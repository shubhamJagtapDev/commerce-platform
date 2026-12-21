package com.commerce.orderprocessing.platform.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.commerce.orderprocessing.platform.PlatformDatabaseTest;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.hibernate.TransactionException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Each tested row of the table in lld.md, section 9.4, with a real failure. */
class DatabaseErrorsTest extends PlatformDatabaseTest {

    @Autowired
    private PlatformTransactionManager transactions;

    @Autowired
    private HikariDataSource pool;

    @Autowired
    private JdbcClient db;

    @Test
    void aLockWait() throws SQLException {
        UUID id = insertRow();
        try (Connection other = pool.getConnection();
                Statement statement = other.createStatement()) {
            other.setAutoCommit(false);
            statement.execute("SELECT 1 FROM platform_test.sql_row WHERE id = '" + id + "' FOR UPDATE");

            Throwable failure = failureOf(() -> db.sql("UPDATE platform_test.sql_row SET label = 'x' WHERE id = :id")
                    .param("id", id)
                    .update());

            other.rollback();
            assertThat(failure).isInstanceOf(UncategorizedSQLException.class);
            assertThat(DatabaseErrors.sqlState(failure)).contains("55P03");
        }
    }

    @Test
    void aSlowStatement() {
        Throwable failure = failureOf(() -> db.sql("SELECT pg_sleep(7)").query().singleRow());

        assertThat(failure).isInstanceOf(QueryTimeoutException.class);
        assertThat(DatabaseErrors.sqlState(failure)).contains("57014");
    }

    @Test
    void aBrokenConstraint() {
        UUID id = insertRow();

        Throwable failure = failureOf(() -> insertRow(id));

        assertThat(failure).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(DatabaseErrors.sqlState(failure)).contains("23505");
    }

    @Test
    void aLostConnection() {
        Throwable failure = catchThrowable(() ->
                db.sql("SELECT pg_terminate_backend(pg_backend_pid())").query().singleRow());

        assertThat(failure).isInstanceOf(DataAccessResourceFailureException.class);
        assertThat(DatabaseErrors.sqlState(failure)).contains("57P01");
    }

    /** The rollback then also fails. Its exception replaces the first one, and it has no SQLState. */
    @Test
    void aConnectionLostInsideATransaction() {
        Throwable failure = failureOf(() ->
                db.sql("SELECT pg_terminate_backend(pg_backend_pid())").query().singleRow());

        assertThat(failure)
                .isInstanceOf(JpaSystemException.class)
                .hasCauseInstanceOf(TransactionException.class)
                .hasRootCauseMessage("Connection is closed");
        assertThat(DatabaseErrors.sqlState(failure)).isEmpty();
    }

    /** The pool copies the SQLState of its last try to connect. */
    @Test
    void aServerThatIsDown() {
        try (HikariDataSource noServer = new HikariDataSource()) {
            noServer.setJdbcUrl("jdbc:postgresql://127.0.0.1:1/none");
            noServer.setConnectionTimeout(500);
            noServer.setInitializationFailTimeout(-1);

            Throwable failure = catchThrowable(
                    () -> JdbcClient.create(noServer).sql("SELECT 1").query().singleRow());

            assertThat(failure).isInstanceOf(CannotGetJdbcConnectionException.class);
            assertThat(DatabaseErrors.sqlState(failure)).contains("08001");
        }
    }

    @Test
    void anEmptyPoolHasNoSqlState() throws SQLException {
        List<Connection> all = new ArrayList<>();
        try {
            for (int i = 0; i < pool.getMaximumPoolSize(); i++) {
                all.add(pool.getConnection());
            }

            Throwable failure = failureOf(() -> {});

            assertThat(failure).isInstanceOf(CannotCreateTransactionException.class);
            assertThat(DatabaseErrors.sqlState(failure)).isEmpty();
        } finally {
            for (Connection connection : all) {
                connection.close();
            }
        }
    }

    @Test
    void anExceptionThatIsNotFromTheDatabase() {
        assertThat(DatabaseErrors.sqlState(new IllegalStateException(new IllegalArgumentException())))
                .isEmpty();
    }

    /** Runs the action in a transaction, as a use case does. */
    private Throwable failureOf(Runnable action) {
        return catchThrowable(() -> new TransactionTemplate(transactions).executeWithoutResult(status -> action.run()));
    }

    private UUID insertRow() {
        UUID id = UUID.randomUUID();
        insertRow(id);
        return id;
    }

    private void insertRow(UUID id) {
        db.sql("INSERT INTO platform_test.sql_row (id, label) VALUES (:id, :label)")
                .param("id", id)
                .param("label", id.toString())
                .update();
    }
}
