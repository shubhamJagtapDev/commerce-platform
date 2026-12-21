package com.commerce.orderprocessing.platform.id;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class UuidV7GeneratorTest {

    private final UuidV7Generator generator = new UuidV7Generator();

    @Test
    void anIdIsAUuidVersion7WithTheCurrentTime() {
        long before = Instant.now().toEpochMilli();

        UUID id = generator.next();

        assertThat(id.version()).isEqualTo(7);
        assertThat(id.variant()).isEqualTo(2);
        assertThat(id.getMostSignificantBits() >>> 16)
                .isBetween(before, Instant.now().toEpochMilli());
    }

    @Test
    void idsAreUniqueAndSortInTheOrderOfCreation() {
        List<UUID> ids = Stream.generate(generator::next).limit(10_000).toList();

        // PostgreSQL compares the bytes, which is the order of the text form. UUID.compareTo is signed.
        assertThat(ids).doesNotHaveDuplicates().isSortedAccordingTo(Comparator.comparing(UUID::toString));
    }
}
