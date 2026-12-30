package com.commerce.stripemock.paymentintent;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.Getter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.jspecify.annotations.Nullable;

@Entity
@Table(name = "charge", schema = "stripe_mock")
@Getter
public class Charge {

    /** Every decline of stripe-mock has this code. {@link DeclineCode} holds the reason. */
    static final String CARD_DECLINED = "card_declined";

    @Id
    private String id;

    private String paymentIntentId;

    private long amount;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(length = 3)
    private String currency;

    @Enumerated(EnumType.STRING)
    private ChargeStatus status;

    private String paymentMethod;

    private @Nullable String failureCode;

    @Enumerated(EnumType.STRING)
    private @Nullable DeclineCode declineCode;

    private Instant createdAt;

    /** For JPA only. */
    protected Charge() {}

    private Charge(String id, PaymentIntent intent, ChargeStatus status, TestCard card, Instant createdAt) {
        this.id = id;
        this.paymentIntentId = intent.getId();
        this.amount = intent.getAmount();
        this.currency = intent.getCurrency();
        this.status = status;
        this.paymentMethod = card.paymentMethod();
        this.createdAt = createdAt;
    }

    /** The card decides it. A charge exists only for a known card, so the card is always found. */
    public RefundBehavior refundBehavior() {
        return TestCard.find(paymentMethod).orElseThrow().refundBehavior();
    }

    static Charge succeeded(String id, PaymentIntent intent, TestCard card, Instant createdAt) {
        return new Charge(id, intent, ChargeStatus.SUCCEEDED, card, createdAt);
    }

    static Charge failed(String id, PaymentIntent intent, TestCard card, Instant createdAt) {
        var charge = new Charge(id, intent, ChargeStatus.FAILED, card, createdAt);
        charge.failureCode = CARD_DECLINED;
        charge.declineCode = card.declineCode();
        return charge;
    }
}
