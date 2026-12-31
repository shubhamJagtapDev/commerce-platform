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
class Event {

    @Id
    private String id;

    @Enumerated(EnumType.STRING)
    private EventType type;

    private @Nullable String scenarioLabel;

    private String body;

    private Instant createdAt;

    /** For JPA only. */
    protected Event() {}

    Event(String id, EventType type, @Nullable String scenarioLabel, String body, Instant createdAt) {
        this.id = id;
        this.type = type;
        this.scenarioLabel = scenarioLabel;
        this.body = body;
        this.createdAt = createdAt;
    }
}
