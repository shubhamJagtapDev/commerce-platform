package com.commerce.orderprocessing;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
@SpringBootTest
@ActiveProfiles("test")
class SchemaBoundaryTest {

    /** The query of schema.md, section 2. */
    private static final String CROSS_SCHEMA_FOREIGN_KEYS = """
            SELECT c.conname, c.conrelid::regclass AS from_table, c.confrelid::regclass AS to_table
              FROM pg_constraint c
              JOIN pg_class f ON f.oid = c.conrelid
              JOIN pg_class t ON t.oid = c.confrelid
             WHERE c.contype = 'f' AND f.relnamespace <> t.relnamespace
            """;

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18.4");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("ORDER_DB_URL", POSTGRES::getJdbcUrl);
        registry.add("ORDER_DB_USER", POSTGRES::getUsername);
        registry.add("ORDER_DB_PASSWORD", POSTGRES::getPassword);
    }

    @Autowired
    private DataSource dataSource;

    @Test
    void theMigrationsCreateOneSchemaForEachModule() throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            assertThat(firstColumn(connection, "SELECT nspname FROM pg_namespace"))
                    .contains("ordering", "inventory", "payment", "notification", "devcatalog", "devcustomer");
        }
    }

    @Test
    void noForeignKeyCrossesTwoSchemas() throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            assertThat(firstColumn(connection, CROSS_SCHEMA_FOREIGN_KEYS)).isEmpty();
        }
    }

    @Test
    void theQueryFindsAForeignKeyThatCrossesTwoSchemas() throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                statement.execute("CREATE TABLE ordering.probe (id int PRIMARY KEY)");
                statement.execute(
                        "CREATE TABLE payment.probe " + "(id int CONSTRAINT crossing_key REFERENCES ordering.probe)");

                assertThat(firstColumn(connection, CROSS_SCHEMA_FOREIGN_KEYS)).containsExactly("crossing_key");
            } finally {
                connection.rollback();
            }
        }
    }

    private static List<String> firstColumn(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
                var rows = statement.executeQuery(sql)) {
            List<String> values = new ArrayList<>();
            while (rows.next()) {
                values.add(rows.getString(1));
            }
            return values;
        }
    }
}
