package com.commerce.orderprocessing.platform.config;

import java.time.Clock;
import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.AbstractDependsOnBeanFactoryPostProcessor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({
    CheckoutProperties.class,
    PaymentProperties.class,
    RecoveryProperties.class,
    ResolverProperties.class,
    JobsProperties.class
})
class PlatformConfiguration {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    StartupCheck startupCheck(
            Environment environment,
            CheckoutProperties checkout,
            PaymentProperties payment,
            RecoveryProperties recovery) {
        return new StartupCheck(environment, checkout, payment, recovery);
    }

    /** Static, because Spring calls this method before it creates this class. */
    @Bean
    static DatabaseAfterStartupCheck databaseAfterStartupCheck() {
        return new DatabaseAfterStartupCheck();
    }

    /** Flyway and JPA both need the {@code DataSource}, so they also wait for the check. */
    static class DatabaseAfterStartupCheck extends AbstractDependsOnBeanFactoryPostProcessor {

        DatabaseAfterStartupCheck() {
            super(DataSource.class, StartupCheck.class);
        }
    }
}
