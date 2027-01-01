package com.commerce.stripemock;

import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * One PostgreSQL for all tests of this project. A test passes the variables of {@code application.yml} and not
 * {@code @ServiceConnection}, so it runs with the real pool and Flyway settings.
 */
public final class StripeMockDatabase {

    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18.4");

    static {
        POSTGRES.start();
    }

    private StripeMockDatabase() {}

    /**
     * The variables as command line arguments, with a random port. All tests share one database, so each start also sends
     * the events that an earlier test left. The webhook URL is a closed port, or they would go to an order service on
     * this machine.
     */
    public static String[] arguments(String profile) {
        return new String[] {
            "--spring.profiles.active=" + profile,
            "--server.port=0",
            "--stripe-mock.webhook.url=http://127.0.0.1:1/webhooks/stripe",
            "--STRIPE_MOCK_DB_URL=" + POSTGRES.getJdbcUrl(),
            "--STRIPE_MOCK_DB_USER=" + POSTGRES.getUsername(),
            "--STRIPE_MOCK_DB_PASSWORD=" + POSTGRES.getPassword()
        };
    }

    /** An own database with the newest schema, for a test that needs a sender with no events of other tests. */
    public static DriverManagerDataSource newDatabase() {
        return newDatabase("latest");
    }

    /** An own database for a test of a migration. It has the schema of this Flyway version and no rows. */
    public static DriverManagerDataSource newDatabase(String flywayVersion) {
        String name = "stripe_mock_" + UUID.randomUUID().toString().replace("-", "");
        JdbcClient.create(dataSource(POSTGRES.getJdbcUrl()))
                .sql("create database " + name)
                .update();
        DriverManagerDataSource database = dataSource("jdbc:postgresql://" + POSTGRES.getHost() + ":"
                + POSTGRES.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT) + "/" + name);
        Flyway.configure()
                .dataSource(database)
                .defaultSchema("stripe_mock")
                .target(flywayVersion)
                .load()
                .migrate();
        return database;
    }

    private static DriverManagerDataSource dataSource(String url) {
        return new DriverManagerDataSource(url, POSTGRES.getUsername(), POSTGRES.getPassword());
    }
}
