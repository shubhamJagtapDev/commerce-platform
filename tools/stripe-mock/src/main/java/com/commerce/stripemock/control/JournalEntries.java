package com.commerce.stripemock.control;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

/**
 * The reads of the journal (schema.md, section 6.9). They name the entities of the other packages only in HQL, so those
 * classes stay package-private. {@code cast} gives the value that the database holds.
 */
@Repository
interface JournalEntries extends JpaRepository<JournalEntry, UUID> {

    List<JournalEntry> findByScenarioLabelOrderByOccurredAtAscIdAsc(String label);

    /** No rule can change a delivery before slice 119-4, so the rule ID is empty. */
    @Query("""
            select cast(delivery.id as string), delivery.attemptedAt, event.id, event.type, delivery.tryNumber,
                   delivery.replyStatus, cast(delivery.failure as string), cast(null as uuid)
              from Event event join WebhookDelivery delivery on delivery.eventId = event.id
             where event.scenarioLabel = :label
             order by delivery.attemptedAt, delivery.id
            """)
    List<JournalReply.DeliveryEntry> findDeliveries(String label);

    @Query("""
            select intent.id, cast(intent.status as string) from PaymentIntent intent
             where intent.scenarioLabel = :label
             order by intent.createdAt, intent.id
            """)
    List<JournalReply.PaymentIntentState> findPaymentIntents(String label);

    /** A charge has no label. It belongs to the label of its intent. */
    @Query("""
            select charge.id, charge.paymentIntentId, cast(charge.status as string)
              from Charge charge join PaymentIntent intent on intent.id = charge.paymentIntentId
             where intent.scenarioLabel = :label
             order by charge.createdAt, charge.id
            """)
    List<JournalReply.ChargeState> findCharges(String label);

    @Query("""
            select refund.id, charge.paymentIntentId, cast(refund.status as string)
              from Refund refund join Charge charge on charge.id = refund.chargeId
             where refund.scenarioLabel = :label
             order by refund.createdAt, refund.id
            """)
    List<JournalReply.RefundState> findRefunds(String label);
}
