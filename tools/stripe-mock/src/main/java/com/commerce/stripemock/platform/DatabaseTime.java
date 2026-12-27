package com.commerce.stripemock.platform;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

/** The time as PostgreSQL stores it. Java can hold nanoseconds, so a saved time would not be equal again. */
public final class DatabaseTime {

    private DatabaseTime() {}

    public static Instant now(Clock clock) {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }
}
