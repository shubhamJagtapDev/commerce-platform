package com.commerce.stripemock.refund;

import com.commerce.stripemock.paymentintent.Charge;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;
import lombok.Getter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.jspecify.annotations.Nullable;

/** A row of {@code refund}. The currency and the intent are on its charge, and not here. */
@Entity
@Table(name = "refund", schema = "stripe_mock")
@Getter
class Refund {

    @Id
    private String id;

    private String chargeId;

    private long amount;

    @Enumerated(EnumType.STRING)
    private RefundStatus status;

    @JdbcTypeCode(SqlTypes.JSON)
    private Map<String, String> metadata;

    /** Set by the code, because a generated column cannot read the label of the intent. */
    private @Nullable String scenarioLabel;

    private @Nullable String pendingReason;

    private @Nullable String failureReason;

    private @Nullable String failureBalanceTransaction;

    private Instant createdAt;

    /** A copy, so that nobody changes the row through it. */
    public Map<String, String> getMetadata() {
        return Collections.unmodifiableMap(new TreeMap<>(metadata));
    }

    /** For JPA only. */
    protected Refund() {}

    private Refund(
            String id,
            Charge charge,
            long amount,
            Map<String, String> metadata,
            @Nullable String scenarioLabel,
            Instant createdAt) {
        this.id = id;
        this.chargeId = charge.getId();
        this.amount = amount;
        this.status = RefundStatus.SUCCEEDED;
        this.metadata = metadata;
        this.scenarioLabel = scenarioLabel;
        this.createdAt = createdAt;
    }

    static Refund succeeded(
            String id,
            Charge charge,
            long amount,
            Map<String, String> metadata,
            @Nullable String scenarioLabel,
            Instant createdAt) {
        return new Refund(id, charge, amount, metadata, scenarioLabel, createdAt);
    }
}
