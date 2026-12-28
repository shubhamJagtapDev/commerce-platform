package com.commerce.stripemock.stripeapi;

import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;

/**
 * Deletes the claims that a stop left (schema.md, section 6.7). A reply commits together with its work, so a claim with
 * no reply proves that no work was done.
 *
 * <p>Spring calls it before the port opens. An {@code ApplicationRunner} would run after that, and could delete the
 * claim of a live call.
 */
@Component
class LeftoverClaimCleanJob implements SmartInitializingSingleton {
    private final IdempotencyRecords idempotencyRecordsRepo;

    public LeftoverClaimCleanJob(IdempotencyRecords idempotencyRecordsRepo) {
        this.idempotencyRecordsRepo = idempotencyRecordsRepo;
    }

    @Override
    public void afterSingletonsInstantiated() {
        idempotencyRecordsRepo.deleteAllClaims();
    }
}
