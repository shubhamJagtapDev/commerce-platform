package com.commerce.orderprocessing.platform.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commerce.orderprocessing.platform.PlatformDatabaseTest;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** The limits of lld.md, sections 8.2 and 9.5, as PostgreSQL sees them. */
class ConnectionLimitsTest extends PlatformDatabaseTest {

    @Autowired
    private JdbcClient db;

    @Autowired
    private HikariDataSource pool;

    @Autowired
    private PlatformTransactionManager transactions;

    @Test
    void theLockLimitComesBackAfterAReset() {
        List<String> limits = new TransactionTemplate(transactions).execute(status -> {
            db.sql("SET LOCAL lock_timeout = '2s'").update();
            String during = show("lock_timeout");
            db.sql("SET LOCAL lock_timeout = DEFAULT").update();
            return List.of(during, show("lock_timeout"));
        });

        assertThat(limits).containsExactly("2s", "3s");
    }

    @Test
    void theStatementLimitStopsASlowStatement() {
        assertThat(show("statement_timeout")).isEqualTo("5s");
        assertThatThrownBy(() -> db.sql("SELECT pg_sleep(7)").query().singleRow())
                .satisfies(
                        failure -> assertThat(DatabaseErrors.sqlState(failure)).contains("57014"));
    }

    @Test
    void thePoolWaitsTwoSecondsForAConnectionAndTenForTheNetwork() throws SQLException {
        assertThat(pool.getConnectionTimeout()).isEqualTo(2000);
        try (Connection connection = pool.getConnection()) {
            assertThat(connection.getNetworkTimeout()).isEqualTo(10_000);
        }
    }

    /** V900 sleeps 5.5 s, so the context of this test already proves that a long migration succeeds. */
    @Test
    void aMigrationHasALockLimitAndNoStatementLimit() {
        assertThat(db.sql("SELECT lock_timeout, statement_timeout FROM platform_test.migration_limits")
                        .query()
                        .singleRow())
                .containsEntry("lock_timeout", "3s")
                .containsEntry("statement_timeout", "0");
    }

    /** Why the limits are in the connection options: a later SET changes the session, not its default. */
    @Test
    void aLimitFromALaterSetIsLostAfterAReset() throws SQLException {
        try (Connection plain = DriverManager.getConnection(pool.getJdbcUrl(), pool.getUsername(), pool.getPassword());
                Statement statement = plain.createStatement()) {
            statement.execute("SET lock_timeout = '3s'");
            statement.execute("SET lock_timeout = DEFAULT");
            try (var row = statement.executeQuery("SHOW lock_timeout")) {
                row.next();
                assertThat(row.getString(1)).isEqualTo("0");
            }
        }
    }

    private String show(String setting) {
        return db.sql("SELECT current_setting(:name)")
                .param("name", setting)
                .query(String.class)
                .single();
    }
}
