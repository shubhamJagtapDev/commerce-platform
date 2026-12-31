package com.commerce.stripemock.platform;

import java.time.Clock;
import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.AbstractDependsOnBeanFactoryPostProcessor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(StripeMockProperties.class)
@EnableScheduling
class PlatformConfiguration {

    /**
     * The pool of the background jobs. With virtual threads on, Spring Boot would run all fixed-delay jobs on one
     * thread, so one slow job would stop the others (lld.md, section 11.2).
     */
    @Bean
    ThreadPoolTaskScheduler taskScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(3);
        scheduler.setThreadNamePrefix("stripe-mock-jobs-");
        return scheduler;
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    StartupCheck startupCheck(StripeMockProperties properties) {
        return new StartupCheck(properties);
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
