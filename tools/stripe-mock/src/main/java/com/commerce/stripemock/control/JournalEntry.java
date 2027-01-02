package com.commerce.stripemock.control;

import com.commerce.stripemock.stripeapi.CallResult;
import com.commerce.stripemock.stripeapi.StripeCall;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import lombok.Getter;
import org.jspecify.annotations.Nullable;

/** A row of {@code journal_entry}: one /v1 call that has a label. It never changes. */
@Entity
@Table(name = "journal_entry", schema = "stripe_mock")
@Getter
class JournalEntry {

    @Id
    private UUID id;

    private String scenarioLabel;

    @Enumerated(EnumType.STRING)
    private FaultOperation operation;

    private @Nullable String objectId;

    private @Nullable String idempotencyKey;

    private boolean replayed;

    private short responseStatus;

    /** No foreign key: the rule can be deleted, and the entry must still name it. */
    private @Nullable UUID faultRuleId;

    /** When the call arrived, and not when its reply was ready. */
    private Instant occurredAt;

    /** For JPA only. */
    protected JournalEntry() {}

    /** The call must have a label. */
    JournalEntry(UUID id, StripeCall call, @Nullable UUID faultRuleId, CallResult result) {
        this.id = id;
        this.scenarioLabel = Objects.requireNonNull(call.label());
        this.operation = FaultOperation.of(call.operation());
        this.objectId = result.objectId();
        this.idempotencyKey = call.idempotencyKey();
        this.replayed = result.replayed();
        this.responseStatus = (short) result.status();
        this.faultRuleId = faultRuleId;
        this.occurredAt = call.arrivedAt();
    }
}
