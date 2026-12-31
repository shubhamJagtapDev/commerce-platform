package com.commerce.stripemock.stripeapi;

import com.commerce.stripemock.platform.DatabaseTime;
import com.commerce.stripemock.platform.StripeMockProperties;
import java.time.Clock;
import java.time.Instant;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Deletes the rows that are older than the retention time, so that an old key is new again (lld.md, section 10.3). */
@Component
class IdempotencyRetentionCleanupJob {
    private static final int BATCH_SIZE = 500;

    private final IdempotencyRecords idempotencyRecordsRepo;
    private final StripeMockProperties properties;
    private final Clock clock;

    public IdempotencyRetentionCleanupJob(
            IdempotencyRecords idempotencyRecordsRepo, StripeMockProperties properties, Clock clock) {
        this.idempotencyRecordsRepo = idempotencyRecordsRepo;
        this.properties = properties;
        this.clock = clock;
    }

    /** Not transactional on purpose: each batch commits by itself. */
    @Scheduled(fixedDelayString = "${stripe-mock.idempotency.cleanup-interval}")
    void deleteOldRecords() {
        Instant limit = DatabaseTime.now(clock).minus(properties.idempotency().retention());
        int deleted;
        do {
            deleted = idempotencyRecordsRepo.deleteOldBatch(limit, BATCH_SIZE);
        } while (deleted == BATCH_SIZE);
    }
}
