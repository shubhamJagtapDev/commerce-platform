package com.commerce.stripemock.stripeapi;

import com.commerce.stripemock.platform.DatabaseTime;
import java.time.Clock;
import java.util.Optional;
import org.springframework.stereotype.Service;

/** Owns {@code idempotency_record}: claim before the work, save with the work, release after a failure (lld.md, section 4). */
@Service
class IdempotencyClaims {
    private static final int MAX_CLAIM_TRIES = 3;
    private final IdempotencyRecords idempotencyRecordsRepo;
    private final Clock clock;

    public IdempotencyClaims(IdempotencyRecords idempotencyRecordsRepo, Clock clock) {
        this.idempotencyRecordsRepo = idempotencyRecordsRepo;
        this.clock = clock;
    }

    /**
     * Inserts first and reads second: two calls can both read "no row", but the primary key lets only one insert win.
     *
     * <p>Not transactional on purpose: the claim must be committed before the work starts, so that other calls see it.
     */
    public ClaimResult claim(StripeCall call) {
        for (int attempt = 1; attempt <= MAX_CLAIM_TRIES; attempt++) {
            int insertedRows = idempotencyRecordsRepo.insertClaim(
                    call.apiKeyHash(),
                    call.requiredKey(),
                    call.requestHash(),
                    call.requestId(),
                    DatabaseTime.now(clock));
            if (insertedRows == 1) {
                return new ClaimResult.Claimed();
            }
            Optional<IdempotencyRecord> existing =
                    idempotencyRecordsRepo.findById(new IdempotencyRecordId(call.apiKeyHash(), call.requiredKey()));
            if (existing.isPresent()) {
                return existing.get().compareWith(call.requestHash());
            }
            // The other call released the idempotencyKey between the two statements: try again.
        }
        return new ClaimResult.InUse();
    }

    /**
     * Joins the open transaction of the work. A refusal of the hook has no work, so there it commits alone. When the claim is gone it throws, so that the work is undone too. Without
     * that, a retry would do the work a second time.
     */
    public void save(StripeCall call, StripeReply reply) {
        int updatedRows = idempotencyRecordsRepo.saveReply(
                call.apiKeyHash(), call.requiredKey(), call.requestId(), (short) reply.statusCode(), reply.body());
        if (updatedRows != 1) {
            throw new IllegalStateException("The claim of this call is gone, so its work is undone.");
        }
    }

    /** No row to delete is normal: the claim was never inserted, or its reply is already saved. */
    public void release(StripeCall call) {
        idempotencyRecordsRepo.deleteClaim(call.apiKeyHash(), call.requiredKey(), call.requestId());
    }
}
