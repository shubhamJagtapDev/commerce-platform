package com.commerce.orderprocessing.platform.config;

import java.time.Duration;
import java.util.Map;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.InvalidConfigurationPropertyValueException;
import org.springframework.core.env.Environment;

/** The limits that each pooled connection starts with, read from the settings of the pool (lld.md, 8.2). */
record DatabaseLimits(Duration lockWait, Duration statement, Duration network) {

    private static final String POOL_PROPERTIES = "spring.datasource.hikari.data-source-properties";
    static final String OPTIONS = POOL_PROPERTIES + ".options";
    static final String SOCKET_TIMEOUT = POOL_PROPERTIES + ".socketTimeout";

    static DatabaseLimits from(Environment environment) {
        Map<String, String> pool = Binder.get(environment)
                .bind(POOL_PROPERTIES, Bindable.mapOf(String.class, String.class))
                .orElse(Map.of());
        String options = pool.getOrDefault("options", "");
        return new DatabaseLimits(
                timeoutIn(options, "lock_timeout"), timeoutIn(options, "statement_timeout"), networkLimit(pool));
    }

    /** PostgreSQL reads a number with no unit as milliseconds, and uses the last value of a repeated option. */
    private static Duration timeoutIn(String options, String name) {
        Matcher matcher = Pattern.compile("-c\\s*" + name + "=(\\d{1,9})(ms|s|min)?(?=\\s|$)")
                .matcher(options);
        MatchResult last = matcher.results()
                .reduce((first, second) -> second)
                .orElseThrow(() -> new InvalidConfigurationPropertyValueException(
                        OPTIONS, options, "It must set " + name + ", for example \"-c " + name + "=3s\"."));
        long amount = Long.parseLong(last.group(1));
        String unit = last.group(2);
        if ("s".equals(unit)) {
            return Duration.ofSeconds(amount);
        }
        return "min".equals(unit) ? Duration.ofMinutes(amount) : Duration.ofMillis(amount);
    }

    private static Duration networkLimit(Map<String, String> pool) {
        String seconds = pool.getOrDefault("socketTimeout", "");
        if (!seconds.matches("\\d{1,9}")) {
            throw new InvalidConfigurationPropertyValueException(
                    SOCKET_TIMEOUT, seconds, "It must be a number of seconds.");
        }
        return Duration.ofSeconds(Long.parseLong(seconds));
    }
}
