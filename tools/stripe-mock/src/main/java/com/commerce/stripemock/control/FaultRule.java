package com.commerce.stripemock.control;

import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;

/** A row of {@code fault_rule}. Only {@code remaining} changes. */
@Entity
@Table(name = "fault_rule", schema = "stripe_mock")
@Getter
class FaultRule {

    @Id
    private UUID id;

    private String scenario;

    @Enumerated(EnumType.STRING)
    private FaultOperation operation;

    @Embedded
    private FaultAction action;

    private int times;

    private int remaining;

    private Instant createdAt;

    /** For JPA only. */
    protected FaultRule() {}

    FaultRule(UUID id, String scenario, FaultOperation operation, FaultAction action, int times, Instant createdAt) {
        this.id = id;
        this.scenario = scenario;
        this.operation = operation;
        this.action = action;
        this.times = times;
        this.remaining = times;
        this.createdAt = createdAt;
    }

    /** Only with the lock of {@link FaultRules#lockOldest}, or two calls can use the last one. */
    void useOnce() {
        remaining--;
    }
}
