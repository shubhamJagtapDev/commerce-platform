package com.commerce.stripemock.control;

import java.time.Instant;
import java.util.UUID;

record FaultRuleReply(
        UUID id,
        String scenario,
        FaultOperation operation,
        FaultActionBody action,
        int times,
        int remaining,
        Instant createdAt) {

    static FaultRuleReply of(FaultRule rule) {
        return new FaultRuleReply(
                rule.getId(),
                rule.getScenario(),
                rule.getOperation(),
                FaultActionBody.of(rule.getAction()),
                rule.getTimes(),
                rule.getRemaining(),
                rule.getCreatedAt());
    }
}
