package com.commerce.stripemock.platform;

import org.springframework.boot.context.properties.source.InvalidConfigurationPropertyValueException;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

/**
 * Refuses every start that is not on a developer machine or in a test (DEC-007 decision 23). {@code /_control} has no
 * authentication.
 *
 * <p>{@code META-INF/spring.factories} registers it. Spring calls it before it reads the first bean, so no other missing
 * setting can hide this refusal.
 */
public class ProfileCheck implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    private static final Profiles ALLOWED = Profiles.of("local", "test");
    private static final Profiles PRODUCTION = Profiles.of("prod", "prd", "stg");

    @Override
    public void initialize(ConfigurableApplicationContext context) {
        Environment environment = context.getEnvironment();
        if (!environment.acceptsProfiles(ALLOWED) || environment.acceptsProfiles(PRODUCTION)) {
            throw new InvalidConfigurationPropertyValueException(
                    "spring.profiles.active",
                    String.join(",", environment.getActiveProfiles()),
                    "stripe-mock starts only with the profile local or test, and never in production.");
        }
    }
}
