package com.commerce.stripemock.control;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import org.jspecify.annotations.Nullable;

/** The {@code action_*} columns of a rule. {@code fault_rule_action_shape} says which of them each type has. */
@Embeddable
record FaultAction(
        @Column(name = "action_type") @Enumerated(EnumType.STRING)
        FaultActionType type,

        @Column(name = "action_phase") @Enumerated(EnumType.STRING) @Nullable
        FaultPhase phase,

        @Column(name = "action_millis") @Nullable Integer millis,
        @Column(name = "action_status") @Nullable Short status,
        @Column(name = "action_code") @Nullable String code,
        @Column(name = "action_count") @Nullable Integer count) {}
