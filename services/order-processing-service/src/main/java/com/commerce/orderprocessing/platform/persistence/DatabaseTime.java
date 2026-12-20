package com.commerce.orderprocessing.platform.persistence;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

/** Time values that PostgreSQL stores with no change. */
public final class DatabaseTime {

    private DatabaseTime() {}

    /** PostgreSQL stores microseconds. Without the cut, a value that we wrote and read back is not equal. */
    public static Instant now(Clock clock) {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    /** The PostgreSQL driver refuses an {@code Instant} as an input value. */
    public static OffsetDateTime toDatabase(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    public static Instant fromDatabase(OffsetDateTime stored) {
        return stored.toInstant();
    }
}
