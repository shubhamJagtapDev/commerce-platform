package com.commerce.stripemock.webhook;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;

/**
 * A row of {@code webhook_delivery}: one finished send of an event. It never changes. Only a {@code 2xx} has a row
 * now, so the column {@code failure} has no field yet (COM-151).
 */
@Entity
@Table(name = "webhook_delivery", schema = "stripe_mock")
@Getter
class WebhookDelivery {

    @Id
    private UUID id;

    private String eventId;

    private int tryNumber;

    private Instant attemptedAt;

    private Short replyStatus;

    /** For JPA only. */
    protected WebhookDelivery() {}

    WebhookDelivery(UUID id, String eventId, int tryNumber, Instant attemptedAt, int replyStatus) {
        this.id = id;
        this.eventId = eventId;
        this.tryNumber = tryNumber;
        this.attemptedAt = attemptedAt;
        this.replyStatus = (short) replyStatus;
    }
}
