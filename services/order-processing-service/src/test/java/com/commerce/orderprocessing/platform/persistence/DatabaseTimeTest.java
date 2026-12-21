package com.commerce.orderprocessing.platform.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class DatabaseTimeTest {

    @Test
    void nowHasTheMicrosecondsThatPostgresqlStores() {
        Clock clock = Clock.fixed(Instant.parse("2026-12-20T10:15:30.123456789Z"), ZoneOffset.UTC);

        assertThat(DatabaseTime.now(clock)).isEqualTo(Instant.parse("2026-12-20T10:15:30.123456Z"));
    }

    @Test
    void anInstantBecomesATimeInUtcAndComesBack() {
        Instant instant = Instant.parse("2026-12-20T10:15:30.123456Z");

        OffsetDateTime stored = DatabaseTime.toDatabase(instant);

        assertThat(stored).isEqualTo(OffsetDateTime.parse("2026-12-20T10:15:30.123456Z"));
        assertThat(stored.getOffset()).isEqualTo(ZoneOffset.UTC);
        assertThat(DatabaseTime.fromDatabase(stored)).isEqualTo(instant);
    }

    @Test
    void aTimeWithAnotherOffsetIsTheSameInstant() {
        assertThat(DatabaseTime.fromDatabase(OffsetDateTime.parse("2026-12-20T15:45:30+05:30")))
                .isEqualTo(Instant.parse("2026-12-20T10:15:30Z"));
    }
}
