package com.commerce.stripemock;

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

    /** The variables as command line arguments, with a random port. */
    public static String[] arguments(String profile) {
        return new String[] {
            "--spring.profiles.active=" + profile,
            "--server.port=0",
            "--STRIPE_MOCK_DB_URL=" + POSTGRES.getJdbcUrl(),
            "--STRIPE_MOCK_DB_USER=" + POSTGRES.getUsername(),
            "--STRIPE_MOCK_DB_PASSWORD=" + POSTGRES.getPassword()
        };
    }
}
