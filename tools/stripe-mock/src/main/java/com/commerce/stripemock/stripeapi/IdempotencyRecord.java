package com.commerce.stripemock.stripeapi;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.security.MessageDigest;
import java.time.Instant;
import lombok.Getter;
import org.jspecify.annotations.Nullable;

/** A row of {@code idempotency_record}: a claim while the reply is empty, then a saved reply. */
@Entity
@Table(name = "idempotency_record", schema = "stripe_mock")
@IdClass(IdempotencyRecordId.class)
@Getter
class IdempotencyRecord {

    @Id
    private byte[] apiKeyHash;

    @Id
    private String idempotencyKey;

    private byte[] requestHash;

    // The Request-Id of the first call.
    private String requestId;

    private @Nullable Short responseStatus;

    private @Nullable String responseBody;

    private Instant createdAt;

    /** For JPA only. The code writes this table with the statements of {@link IdempotencyRecords}. */
    protected IdempotencyRecord() {}

    /** The hash comes first: another body is refused also while the first call still runs (flows.md, section 5). */
    ClaimResult compareWith(byte[] otherRequestHash) {
        if (!MessageDigest.isEqual(requestHash, otherRequestHash)) {
            return new ClaimResult.OtherBody();
        }
        if (responseStatus == null || responseBody == null) {
            return new ClaimResult.InUse();
        }
        return new ClaimResult.Saved(new StripeReply(responseStatus, responseBody, null), requestId);
    }
}
