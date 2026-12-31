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

    /** The only pending reason of stripe-mock. */
    private static final String INSUFFICIENT_FUNDS = "insufficient_funds";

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

    /** When RefundStatusChangeJob changes this refund. Null: it never changes. */
    private @Nullable Instant autoChangeAt;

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
            RefundStatus status,
            Map<String, String> metadata,
            @Nullable String scenarioLabel,
            Instant createdAt) {
        this.id = id;
        this.chargeId = charge.getId();
        this.amount = amount;
        this.status = status;
        this.metadata = metadata;
        this.scenarioLabel = scenarioLabel;
        this.createdAt = createdAt;
    }

    /** The money arrived. */
    void settle() {
        this.status = RefundStatus.SUCCEEDED;
        this.pendingReason = null;
        this.autoChangeAt = null;
    }

    /** The money came back. {@code balanceTransaction} is the ID of that movement. */
    void fail(String reason, String balanceTransaction) {
        this.status = RefundStatus.FAILED;
        this.failureReason = reason;
        this.failureBalanceTransaction = balanceTransaction;
        this.pendingReason = null;
        this.autoChangeAt = null;
    }

    static Refund succeeded(
            String id,
            Charge charge,
            long amount,
            Map<String, String> metadata,
            @Nullable String scenarioLabel,
            Instant createdAt) {
        return new Refund(id, charge, amount, RefundStatus.SUCCEEDED, metadata, scenarioLabel, createdAt);
    }

    /** {@code succeeded} now. {@code RefundStatusChangeJob} makes it {@code failed} at {@code failsAt}. */
    static Refund failingLater(
            String id,
            Charge charge,
            long amount,
            Map<String, String> metadata,
            @Nullable String scenarioLabel,
            Instant createdAt,
            Instant failsAt) {
        var refund = new Refund(id, charge, amount, RefundStatus.SUCCEEDED, metadata, scenarioLabel, createdAt);
        refund.autoChangeAt = failsAt;
        return refund;
    }

    /** {@code pending} now. {@code RefundStatusChangeJob} makes it {@code succeeded} at {@code settlesAt}. */
    static Refund pending(
            String id,
            Charge charge,
            long amount,
            Map<String, String> metadata,
            @Nullable String scenarioLabel,
            Instant createdAt,
            Instant settlesAt) {
        var refund = new Refund(id, charge, amount, RefundStatus.PENDING, metadata, scenarioLabel, createdAt);
        refund.pendingReason = INSUFFICIENT_FUNDS;
        refund.autoChangeAt = settlesAt;
        return refund;
    }
}
