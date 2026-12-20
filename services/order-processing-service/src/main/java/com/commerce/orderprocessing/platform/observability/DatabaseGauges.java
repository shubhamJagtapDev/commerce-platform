package com.commerce.orderprocessing.platform.observability;

import io.micrometer.core.instrument.Clock;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.function.DoubleSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Registers gauges that read the database at most once every 30 s, so a fast scraper cannot load it. */
@Component
public class DatabaseGauges {

    private static final Logger LOG = LoggerFactory.getLogger(DatabaseGauges.class);
    private static final long MAX_AGE_NANOS = Duration.ofSeconds(30).toNanos();

    private final MeterRegistry registry;

    public DatabaseGauges(MeterRegistry registry) {
        this.registry = registry;
    }

    /**
     * Registers a gauge with no labels.
     *
     * @param query reads the value. It runs on the thread of the scrape, not at the registration. After a failure the
     *     gauge has no value ({@code NaN}) until the next read.
     */
    public void register(String name, String description, DoubleSupplier query) {
        CachedQuery cached = new CachedQuery(name, query, registry.config().clock());
        Gauge.builder(name, cached::value).description(description).register(registry);
    }

    private static final class CachedQuery {

        private final String gauge;
        private final DoubleSupplier query;
        private final Clock clock;
        private boolean read;
        private long readAtNanos;
        private double value;

        CachedQuery(String gauge, DoubleSupplier query, Clock clock) {
            this.gauge = gauge;
            this.query = query;
            this.clock = clock;
        }

        /** Synchronized, so two scrapes at the same moment also make one query. */
        synchronized double value() {
            long now = clock.monotonicTime();
            if (!read || now - readAtNanos >= MAX_AGE_NANOS) {
                read = true;
                readAtNanos = now;
                value = readDatabase();
            }
            return value;
        }

        private double readDatabase() {
            try {
                return query.getAsDouble();
            } catch (RuntimeException exception) {
                // A failed gauge must not break the scrape of the other metrics. The missing value shows the failure.
                LOG.warn("The gauge {} could not read the database", gauge, exception);
                return Double.NaN;
            }
        }
    }
}
