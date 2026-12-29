package com.commerce.stripemock.paymentintent;

import com.fasterxml.jackson.annotation.JsonValue;
import jakarta.persistence.EnumeratedValue;

/** Why a card was declined, with Stripe's text for it (api.md, section 2.6). */
enum DeclineCode {
    GENERIC_DECLINE("generic_decline", "Your card was declined."),
    INSUFFICIENT_FUNDS("insufficient_funds", "Your card has insufficient funds.");

    @EnumeratedValue
    @JsonValue
    final String value;

    final String message;

    DeclineCode(String value, String message) {
        this.value = value;
        this.message = message;
    }
}
