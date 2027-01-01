package com.commerce.stripemock.webhook;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import org.jspecify.annotations.Nullable;

/**
 * A row of {@code webhook_delivery}: one finished send of an event. It never changes. It has a reply status or a
 * failure, and never both.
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

    private @Nullable Short replyStatus;

    @Enumerated(EnumType.STRING)
    private @Nullable WebhookSendFailure failure;

    /** For JPA only. */
    protected WebhookDelivery() {}

    WebhookDelivery(UUID id, String eventId, int tryNumber, WebhookSendResult result) {
        this.id = id;
        this.eventId = eventId;
        this.tryNumber = tryNumber;
        this.attemptedAt = result.attemptedAt();
        this.replyStatus = result.status() == null ? null : result.status().shortValue();
        this.failure = result.failure();
    }
}
