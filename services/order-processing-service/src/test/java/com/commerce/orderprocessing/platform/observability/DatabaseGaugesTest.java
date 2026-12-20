package com.commerce.orderprocessing.platform.observability;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.MockClock;
import io.micrometer.core.instrument.simple.SimpleConfig;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class DatabaseGaugesTest {

    private final MockClock clock = new MockClock();
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry(SimpleConfig.DEFAULT, clock);
    private final AtomicInteger queries = new AtomicInteger();

    @Test
    void twoReadsWithinThirtySecondsMakeOneQuery() {
        new DatabaseGauges(registry).register("order.overdue.age", "Seconds", queries::incrementAndGet);

        assertThat(gauge()).isEqualTo(1);
        clock.add(Duration.ofMillis(29_999));
        assertThat(gauge()).isEqualTo(1);
        assertThat(queries).hasValue(1);

        clock.add(Duration.ofMillis(1));
        assertThat(gauge()).isEqualTo(2);
        assertThat(queries).hasValue(2);
    }

    @Test
    void aStartWithNoScrapeMakesNoQuery() {
        new DatabaseGauges(registry).register("order.overdue.age", "Seconds", queries::incrementAndGet);

        assertThat(queries).hasValue(0);
    }

    /** An old value would look healthy during an outage, and a retry at each scrape would load a sick database. */
    @Test
    void aFailedQueryGivesNoValueAndIsNotRepeatedWithinThirtySeconds() {
        new DatabaseGauges(registry).register("order.overdue.age", "Seconds", () -> {
            if (queries.incrementAndGet() == 2) {
                throw new IllegalStateException("the database is down");
            }
            return 7;
        });
        assertThat(gauge()).isEqualTo(7);

        clock.add(Duration.ofSeconds(30));
        assertThat(gauge()).isNaN();
        assertThat(gauge()).isNaN();
        assertThat(queries).hasValue(2);

        clock.add(Duration.ofSeconds(30));
        assertThat(gauge()).isEqualTo(7);
    }

    private double gauge() {
        return registry.get("order.overdue.age").gauge().value();
    }
}
