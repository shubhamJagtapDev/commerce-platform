package com.commerce.orderprocessing.platform;

import com.commerce.persistencefixture.JpaRow;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * One PostgreSQL and one context for the platform tests. It sets only the variables of {@code application.yml}, and no
 * {@code @ServiceConnection}, so the tests use the real pool and Flyway settings.
 */
@SpringBootTest(
        properties = "spring.flyway.locations=classpath:db/migration,classpath:db/platform-test",
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@AutoConfigureMetrics // Tests switch the Prometheus endpoint off by default.
@Import(PlatformDatabaseTest.Entities.class)
public abstract class PlatformDatabaseTest {

    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18.4");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("ORDER_DB_URL", POSTGRES::getJdbcUrl);
        registry.add("ORDER_DB_USER", POSTGRES::getUsername);
        registry.add("ORDER_DB_PASSWORD", POSTGRES::getPassword);
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EntityScan(basePackageClasses = JpaRow.class)
    static class Entities {}
}
