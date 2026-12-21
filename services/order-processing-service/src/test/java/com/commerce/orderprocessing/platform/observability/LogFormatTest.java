package com.commerce.orderprocessing.platform.observability;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.Environment;

/**
 * Which log format each profile gets from the real YAML files (lld.md, section 14).
 *
 * <p>It reads the settings and does not start the logging system, so the other tests of this JVM keep the JSON logs.
 */
class LogFormatTest {

    private static final String STRUCTURED = "logging.structured.format.console";
    private static final String PATTERN = "logging.pattern.console";

    private final ApplicationContextRunner runner =
            new ApplicationContextRunner().withInitializer(new ConfigDataApplicationContextInitializer());

    @ParameterizedTest
    @ValueSource(strings = {"prod", "local,dev-ui", "test"})
    void everyProfileWithoutIdeaWritesEcsJson(String profiles) {
        runner.withPropertyValues("spring.profiles.active=" + profiles).run(context -> {
            Environment environment = context.getEnvironment();
            assertThat(environment.getProperty(STRUCTURED)).isEqualTo("ecs");
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"local,idea", "local,dev-ui,idea"})
    void theIdeaProfileWritesPlainTextWithTheLogFields(String profiles) {
        runner.withPropertyValues("spring.profiles.active=" + profiles).run(context -> {
            Environment environment = context.getEnvironment();
            assertThat(environment.getProperty(STRUCTURED)).isEmpty();
            // "%mdc" prints every LogField that LogContext set.
            assertThat(environment.getProperty(PATTERN)).contains("%mdc");
        });
    }
}
