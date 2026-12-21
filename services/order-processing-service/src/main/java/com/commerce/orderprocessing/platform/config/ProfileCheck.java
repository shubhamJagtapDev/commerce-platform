package com.commerce.orderprocessing.platform.config;

import org.springframework.boot.context.properties.source.InvalidConfigurationPropertyValueException;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

/**
 * Refuses the development, fault and IDE profiles in production (EC77).
 *
 * <p>{@code idea} writes plain-text logs. In production, the log collector needs ECS JSON (lld.md, section 14).
 *
 * <p>{@code META-INF/spring.factories} registers it. Spring calls it before it reads the first bean, so no other missing
 * setting can hide this refusal.
 */
public class ProfileCheck implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    private static final Profiles PRODUCTION = Profiles.of("prod", "prd", "stg");
    private static final Profiles DEVELOPER = Profiles.of("local", "test");
    private static final Profiles UNSAFE_IN_PRODUCTION = Profiles.of("dev-ui", "fault-injection", "idea");

    /** A start that does not say "this is a developer machine" counts as production. */
    static boolean isDeveloperMachine(Environment environment) {
        return environment.acceptsProfiles(DEVELOPER) && !environment.acceptsProfiles(PRODUCTION);
    }

    @Override
    public void initialize(ConfigurableApplicationContext context) {
        Environment environment = context.getEnvironment();
        if (environment.acceptsProfiles(UNSAFE_IN_PRODUCTION) && !isDeveloperMachine(environment)) {
            throw new InvalidConfigurationPropertyValueException(
                    "spring.profiles.active",
                    String.join(",", environment.getActiveProfiles()),
                    "The profiles dev-ui, fault-injection and idea start only with local or test, and never in production.");
        }
    }
}
