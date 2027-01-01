package com.commerce.stripemock.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The rows of the Stripe objects and events, as schema.md 2.1 describes them. It reads them, and it sets up a refund
 * state without a wait for the job.
 */
public final class StripeRows {

    public record ChargeRow(
            String id,
            long amount,
            String currency,
            String status,
            String paymentMethod,
            @Nullable String failureCode,
            @Nullable String declineCode) {}

    public record EventRow(String id, String type, String body) {}

    public record RefundRow(
            String id, long amount, String status, @Nullable String scenarioLabel) {}

    /** {@code idVersion} is the version of the UUID. */
    public record DeliveryRow(
            int tryNumber,
            @Nullable Integer replyStatus,
            @Nullable String failure,
            int idVersion) {}

    private final StripeMockTestApplication stripeMock;

    public StripeRows(StripeMockTestApplication stripeMock) {
        this.stripeMock = stripeMock;
    }

    public String intentStatus(String intentId) {
        return stripeMock
                .jdbc()
                .sql("select status from stripe_mock.payment_intent where id = ?")
                .param(intentId)
                .query(String.class)
                .single();
    }

    public List<ChargeRow> charges(String intentId) {
        return stripeMock.jdbc().sql("""
                        select id, amount, currency, status, payment_method, failure_code, decline_code
                          from stripe_mock.charge where payment_intent_id = ? order by created_at
                        """).param(intentId).query(ChargeRow.class).list();
    }

    public List<RefundRow> refunds(String intentId) {
        return stripeMock.jdbc().sql("""
                        select r.id, r.amount, r.status, r.scenario_label
                          from stripe_mock.refund r join stripe_mock.charge c on c.id = r.charge_id
                         where c.payment_intent_id = ? order by r.created_at
                        """).param(intentId).query(RefundRow.class).list();
    }

    /** Makes the refund {@code failed}, as the job does, but at once. */
    public void failRefund(String refundId) {
        int changed = stripeMock.jdbc().sql("""
                        update stripe_mock.refund
                           set status = 'failed', failure_reason = 'expired_or_canceled_card',
                               failure_balance_transaction = 'txn_000000000000000000000001'
                         where id = ?
                        """).param(refundId).update();
        assertThat(changed).isEqualTo(1);
    }

    /**
     * Gives all refunds of the intent one time, so that only their ID can order them. Returns the IDs, highest first:
     * the collation of the database decides what is higher.
     */
    public List<String> giveRefundsTheSameTime(String intentId) {
        stripeMock.jdbc().sql("""
                        update stripe_mock.refund set created_at = '2026-01-01T00:00:00Z'
                         where charge_id in (select id from stripe_mock.charge where payment_intent_id = ?)
                        """).param(intentId).update();
        return stripeMock.jdbc().sql("""
                        select r.id from stripe_mock.refund r join stripe_mock.charge c on c.id = r.charge_id
                         where c.payment_intent_id = ? order by r.id desc
                        """).param(intentId).query(String.class).list();
    }

    /** Each test uses its own label, so this finds only its own events. */
    public List<EventRow> events(String label) {
        return stripeMock
                .jdbc()
                .sql("select id, type, body from stripe_mock.event where scenario_label = ? order by created_at")
                .param(label)
                .query(EventRow.class)
                .list();
    }

    public String deliveryStatus(String eventId) {
        return stripeMock
                .jdbc()
                .sql("select delivery_status from stripe_mock.event where id = ?")
                .param(eventId)
                .query(String.class)
                .single();
    }

    /** {@code null} when the event is final. */
    public @Nullable Instant nextAttemptAt(String eventId) {
        return stripeMock
                .jdbc()
                .sql("select next_attempt_at from stripe_mock.event where id = ?")
                .param(eventId)
                .query((row, number) -> row.getObject(1, OffsetDateTime.class))
                .optional()
                .map(OffsetDateTime::toInstant)
                .orElse(null);
    }

    /** One row for each finished send of the event. */
    public List<DeliveryRow> deliveries(String eventId) {
        return stripeMock
                .jdbc()
                .sql("""
                        select try_number, reply_status, failure, uuid_extract_version(id) as id_version
                          from stripe_mock.webhook_delivery where event_id = ? order by try_number
                        """)
                .param(eventId)
                .query(DeliveryRow.class)
                .list();
    }

    /** The start of each finished send of the event, in the order of the tries. */
    public List<Instant> attemptTimes(String eventId) {
        return stripeMock
                .jdbc()
                .sql("select attempted_at from stripe_mock.webhook_delivery where event_id = ? order by try_number")
                .param(eventId)
                .query((row, number) -> row.getObject(1, OffsetDateTime.class).toInstant())
                .list();
    }
}
