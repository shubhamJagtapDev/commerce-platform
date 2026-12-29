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

@Entity
@Table(name = "charge", schema = "stripe_mock")
@Getter
class Charge {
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

    static Charge succeeded(String id, PaymentIntent intent, TestCard card, Instant createdAt) {
        return new Charge(id, intent, ChargeStatus.SUCCEEDED, card, createdAt);
    }
}
