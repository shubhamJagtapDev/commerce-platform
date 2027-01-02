package com.commerce.stripemock.webhook;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.Getter;
import org.jspecify.annotations.Nullable;

/** A row of {@code event}. The body is exact text, because each send must use the same bytes. */
@Entity
@Table(name = "event", schema = "stripe_mock")
@Getter
public class Event {

    @Id
    private String id;

    @Enumerated(EnumType.STRING)
    private EventType type;

    private @Nullable String scenarioLabel;

    private String body;

    @Enumerated(EnumType.STRING)
    private DeliveryStatus deliveryStatus;

    private @Nullable Instant nextAttemptAt;

    private Instant createdAt;

    /** For JPA only. */
    protected Event() {}

    /** A new event is due at once. */
    Event(String id, EventType type, @Nullable String scenarioLabel, String body, Instant createdAt) {
        this.id = id;
        this.type = type;
        this.scenarioLabel = scenarioLabel;
        this.body = body;
        this.createdAt = createdAt;
        this.deliveryStatus = DeliveryStatus.PENDING;
        this.nextAttemptAt = createdAt;
    }

    /** For the lease now, and for a retry later. A {@link DeliveryHook} uses it for a late event or a copy. */
    public void dueAt(Instant time) {
        this.deliveryStatus = DeliveryStatus.PENDING;
        this.nextAttemptAt = time;
    }

    /** Final. {@code event_next_attempt_iff_pending} allows a next attempt only for a pending event. */
    public void markDelivered() {
        this.deliveryStatus = DeliveryStatus.DELIVERED;
        this.nextAttemptAt = null;
    }

    /** Final. The last retry failed too, so the event is not sent again. */
    void markFailed() {
        this.deliveryStatus = DeliveryStatus.FAILED;
        this.nextAttemptAt = null;
    }
}
