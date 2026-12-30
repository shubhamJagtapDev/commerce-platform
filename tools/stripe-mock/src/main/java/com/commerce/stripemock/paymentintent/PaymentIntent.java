package com.commerce.stripemock.paymentintent;

import jakarta.persistence.Column;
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
import org.hibernate.annotations.Generated;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.jspecify.annotations.Nullable;

/** A row of {@code payment_intent}. It has no setters: a later method changes all fields that belong together. */
@Entity
@Table(name = "payment_intent", schema = "stripe_mock")
@Getter
public class PaymentIntent {

    @Id
    private String id;

    private long amount;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(length = 3)
    private String currency;

    @Enumerated(EnumType.STRING)
    private PaymentIntentStatus status;

    @Enumerated(EnumType.STRING)
    private CaptureMethod captureMethod;

    private boolean redirectsAllowed;

    @JdbcTypeCode(SqlTypes.JSON)
    private Map<String, String> metadata;

    /** PostgreSQL computes it from the metadata. */
    @Generated
    @Column(insertable = false, updatable = false)
    private @Nullable String scenarioLabel;

    private @Nullable String latestChargeId;

    private @Nullable Instant canceledAt;

    @Enumerated(EnumType.STRING)
    private @Nullable CancellationReason cancellationReason;

    private Instant createdAt;

    /** A copy, so that nobody changes the row through it. */
    public Map<String, String> getMetadata() {
        return Collections.unmodifiableMap(new TreeMap<>(metadata));
    }

    /** For JPA only. */
    protected PaymentIntent() {}

    PaymentIntent(String id, CreateCommand command, Instant createdAt) {
        this.id = id;
        this.amount = command.amount();
        this.currency = command.currency();
        this.status = PaymentIntentStatus.REQUIRES_PAYMENT_METHOD;
        this.captureMethod = command.captureMethod();
        this.redirectsAllowed = command.redirectsAllowed();
        this.metadata = command.metadata();
        this.createdAt = createdAt;
    }

    boolean canConfirm() {
        return isOpen();
    }

    boolean canCancel() {
        return isOpen();
    }

    /** {@code succeeded} and {@code canceled} are final. */
    private boolean isOpen() {
        return this.status.equals(PaymentIntentStatus.REQUIRES_PAYMENT_METHOD)
                || this.status.equals(PaymentIntentStatus.REQUIRES_ACTION);
    }

    void succeed(String chargeId) {
        this.status = PaymentIntentStatus.SUCCEEDED;
        this.latestChargeId = chargeId;
    }

    /** The intent is open again, also after {@code requires_action}. */
    void decline(String chargeId) {
        this.status = PaymentIntentStatus.REQUIRES_PAYMENT_METHOD;
        this.latestChargeId = chargeId;
    }

    /** No charge exists for this confirm, so the latest charge stays. */
    void requireAction() {
        this.status = PaymentIntentStatus.REQUIRES_ACTION;
    }

    /** The latest charge stays: after a decline, it is still the failed one. */
    void cancel(@Nullable CancellationReason reason, Instant now) {
        this.status = PaymentIntentStatus.CANCELED;
        this.canceledAt = now;
        this.cancellationReason = reason;
    }
}
