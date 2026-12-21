package com.commerce.orderprocessing;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Sets the variables of {@code application.yml} for a container. A test uses this and not {@code @ServiceConnection}, so
 * it runs with the real pool and Flyway settings.
 */
public final class OrderDatabaseVariables {

    private OrderDatabaseVariables() {}

    public static void register(DynamicPropertyRegistry registry, PostgreSQLContainer postgres) {
        registry.add("ORDER_DB_URL", postgres::getJdbcUrl);
        registry.add("ORDER_DB_USER", postgres::getUsername);
        registry.add("ORDER_DB_PASSWORD", postgres::getPassword);
    }
}
