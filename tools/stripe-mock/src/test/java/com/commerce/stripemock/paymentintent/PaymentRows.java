package com.commerce.stripemock.paymentintent;

import com.commerce.stripemock.support.StripeMockTestApplication;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** Reads {@code payment_intent}, {@code charge} and {@code event} as schema.md 2.1 describes them. */
final class PaymentRows {

    record ChargeRow(
            String id,
            long amount,
            String currency,
            String status,
            String paymentMethod,
            @Nullable String failureCode,
            @Nullable String declineCode) {}

    record EventRow(String id, String type, String body) {}

    private final StripeMockTestApplication stripeMock;

    PaymentRows(StripeMockTestApplication stripeMock) {
        this.stripeMock = stripeMock;
    }

    String intentStatus(String intentId) {
        return stripeMock
                .jdbc()
                .sql("select status from stripe_mock.payment_intent where id = ?")
                .param(intentId)
                .query(String.class)
                .single();
    }

    List<ChargeRow> charges(String intentId) {
        return stripeMock.jdbc().sql("""
                        select id, amount, currency, status, payment_method, failure_code, decline_code
                          from stripe_mock.charge where payment_intent_id = ? order by created_at
                        """).param(intentId).query(ChargeRow.class).list();
    }

    /** Each test uses its own label, so this finds only its own events. */
    List<EventRow> events(String label) {
        return stripeMock
                .jdbc()
                .sql("select id, type, body from stripe_mock.event where scenario_label = ? order by created_at")
                .param(label)
                .query(EventRow.class)
                .list();
    }
}
