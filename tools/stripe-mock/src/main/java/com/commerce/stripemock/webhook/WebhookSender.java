package com.commerce.stripemock.webhook;

import com.commerce.stripemock.platform.DatabaseTime;
import com.commerce.stripemock.platform.LogField;
import com.commerce.stripemock.platform.StripeMockProperties;
import com.commerce.stripemock.platform.UuidV7Generator;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.slf4j.MDC;
import org.springframework.data.domain.Limit;
import org.springframework.http.HttpStatusCode;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.ResourceAccessException;

/**
 * Sends the committed events, one at a time: claim, send, record (lld.md, section 10.1). The claim and the record are two
 * short transactions, and the HTTP call is between them.
 */
@Slf4j
@Component
class WebhookSender {

    private final Events eventsRepo;
    private final WebhookDeliveries deliveriesRepo;
    private final EntityManager entityManager;
    private final TransactionTemplate transaction;
    private final WebhookClient client;
    private final UuidV7Generator uuids;
    private final Clock clock;
    private final Duration lease;

    WebhookSender(
            Events eventsRepo,
            WebhookDeliveries deliveriesRepo,
            EntityManager entityManager,
            TransactionTemplate transaction,
            WebhookClient client,
            UuidV7Generator uuids,
            Clock clock,
            StripeMockProperties properties) {
        this.eventsRepo = eventsRepo;
        this.deliveriesRepo = deliveriesRepo;
        this.entityManager = entityManager;
        this.transaction = transaction;
        this.client = client;
        this.uuids = uuids;
        this.clock = clock;
        this.lease = properties.webhook().lease();
    }

    /** What the send and the record need from the event, after its transaction has ended. */
    private record EventClaim(
            String eventId, EventType type, @Nullable String label, String body, Instant leaseUntil) {}

    /** A webhook delivery send that got a {@code 2xx}. {@code attemptedAt} is only stored; it never decides who owns the event. */
    private record WebhookDeliveredSend(Instant attemptedAt, int replyStatus) {}

    /**
     * Not transactional on purpose: the HTTP call must run with no open transaction. It sends until nothing is due, or
     * until a stop interrupts the thread.
     */
    @Scheduled(fixedDelayString = "${stripe-mock.webhook.poll-interval}")
    void sendDueEvents() {
        while (!Thread.currentThread().isInterrupted()) {
            // Commits before the send, so a slow receiver holds no connection and no row lock.
            Optional<EventClaim> claim = transaction.execute(_ -> claimNextEvent());
            if (claim.isEmpty()) {
                return;
            }
            sendAndRecord(claim.get());
        }
    }

    /**
     * Moves the next attempt to the end of the lease, so no other run takes the event during the webhook send. After a crash,
     * nobody has to clean up: the lease ends, and the event is due again.
     */
    private Optional<EventClaim> claimNextEvent() {
        Instant now = DatabaseTime.now(clock);
        List<Event> dueEvents = eventsRepo.lockDue(now, Limit.of(1));
        if (dueEvents.isEmpty()) {
            return Optional.empty();
        }
        Event event = dueEvents.getFirst();
        Instant leaseUntil = now.plus(lease);
        event.dueAt(leaseUntil);
        return Optional.of(
                new EventClaim(event.getId(), event.getType(), event.getScenarioLabel(), event.getBody(), leaseUntil));
    }

    private void sendAndRecord(EventClaim eventClaim) {
        if (eventClaim.label() != null) {
            MDC.put(LogField.LABEL, eventClaim.label());
        }
        try {
            Optional<WebhookDeliveredSend> delivered = sendWebhook(eventClaim);
            // A second transaction: the one of the claim ended before the webhook send.
            delivered.ifPresent(
                    deliverySend -> transaction.executeWithoutResult((_) -> recordDelivered(eventClaim, deliverySend)));
        } finally {
            // The thread belongs to a pool, so the next job would show this label.
            MDC.remove(LogField.LABEL);
        }
    }

    /**
     * Empty after a failed send: a status that is not {@code 2xx}, or no reply. Then nothing is recorded, as after a
     * crash, and the event is sent again when its lease ends. COM-151 adds the retry times and the limit.
     */
    private Optional<WebhookDeliveredSend> sendWebhook(EventClaim eventClaim) {
        Instant attemptedAt = DatabaseTime.now(clock);
        try {
            int replyStatus = client.send(eventClaim.body());
            if (HttpStatusCode.valueOf(replyStatus).is2xxSuccessful()) {
                return Optional.of(new WebhookDeliveredSend(attemptedAt, replyStatus));
            }
            log.warn("{} {} → {}", eventClaim.eventId(), eventClaim.type().value, replyStatus);

        } catch (ResourceAccessException noReply) {
            log.warn("{} {} → no reply: {}", eventClaim.eventId(), eventClaim.type().value, noReply.getMessage());
        }
        return Optional.empty();
    }

    /** The delivery row and the final state of the event commit together. */
    private void recordDelivered(EventClaim eventClaim, WebhookDeliveredSend delivered) {
        Event event = eventsRepo.lockById(eventClaim.eventId()).orElseThrow();

        // An equal time proves that no other run claimed the event after us. The lock keeps this true until the commit.
        // DatabaseTime makes the times comparable: PostgreSQL stores microseconds.
        if (!eventClaim.leaseUntil().equals(event.getNextAttemptAt())) {
            log.warn("{} was sent, but its lease ended and another run took it", eventClaim.eventId());
            return;
        }
        int tryNumber = deliveriesRepo.countByEventId(event.getId()) + 1;
        WebhookDelivery deliveryRecord = new WebhookDelivery(
                uuids.next(), eventClaim.eventId(), tryNumber, delivered.attemptedAt(), delivered.replyStatus());
        entityManager.persist(deliveryRecord);
        event.markDelivered();
        log.info(
                "{} {} try {} → {}", eventClaim.eventId(), eventClaim.type().value, tryNumber, delivered.replyStatus());
    }
}
