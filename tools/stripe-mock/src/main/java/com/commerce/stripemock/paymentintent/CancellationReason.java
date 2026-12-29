package com.commerce.stripemock.paymentintent;

import com.fasterxml.jackson.annotation.JsonValue;
import jakarta.persistence.EnumeratedValue;

/** The reasons that a caller may send (api.md, section 3.4). The database and the reply both use the lower-case value. */
enum CancellationReason {
    DUPLICATE("duplicate"),
    FRAUDULENT("fraudulent"),
    REQUESTED_BY_CUSTOMER("requested_by_customer"),
    ABANDONED("abandoned");

    @EnumeratedValue
    @JsonValue
    final String value;

    CancellationReason(String value) {
        this.value = value;
    }
}
